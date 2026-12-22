import com.shafayat.javrimulti.Downloads;
import com.shafayat.javrimulti.SelfTest;
import com.shafayat.javrimulti.ReplyExtractor;
import com.shafayat.javrimulti.UpdateCheck;
import com.shafayat.javrimulti.DataDb;
import com.shafayat.javrimulti.BackupData;
import com.shafayat.javrimulti.TeamPower;
import com.shafayat.javrimulti.Phase6;
import com.shafayat.javrimulti.Phase7;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * znode v37 fixture harness (JVM, no device). Runs cases.json
 * against ReplyExtractor/ReplyCleaner plus pure-helper asserts for
 * Downloads.sanitizeName and UpdateCheck hash/fingerprint parsing.
 * Run: tools/fixtures/run.sh   Exit 0 = all pass.
 */
public final class FixtureTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean cond, String detail) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else {
            failed++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    public static void main(String[] args) throws Exception {
        String json = Files.readString(Path.of(
            args.length > 0 ? args[0] : "cases.json"));
        Map<String, Object> root = obj(new Json(json).parse());
        for (Object c : arr(root.get("cases"))) runCase(obj(c));
        unitAsserts();
        System.out.println("----");
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void runCase(Map<String, Object> c) {
        String name = str(c, "name");
        String type = str(c, "type");
        String sent = str(c, "sent");
        Map<String, Object> expect = obj(c.get("expect"));
        try {
            if (type.equals("extract")) {
                ReplyExtractor.Snapshot base = snap(obj(c.get("baseline")));
                ReplyExtractor.Snapshot cur = snap(obj(c.get("current")));
                ReplyExtractor.Result ex =
                    ReplyExtractor.extract(base, cur, sent);
                if (expect.containsKey("ok")) {
                    check(name + " ok=" + expect.get("ok"),
                        ex.ok() == bool(expect, "ok"), ex.diag());
                }
                if (expect.containsKey("method")) {
                    check(name + " method",
                        ex.method.equals(str(expect, "method")), ex.diag());
                }
                if (expect.containsKey("cleanEquals")) {
                    check(name + " clean",
                        ex.clean.equals(str(expect, "cleanEquals")),
                        "clean=<" + ex.clean + ">");
                }
                if (expect.containsKey("rejectReason")) {
                    check(name + " rejectReason",
                        ex.rejectReason.equals(str(expect, "rejectReason")),
                        ex.diag());
                }
                if (expect.containsKey("ladderContains")) {
                    check(name + " ladder",
                        ex.ladder.contains(
                            str(expect, "ladderContains")),
                        ex.diag());
                }
                if (expect.containsKey("state")) {
                    check(name + " state",
                        ReplyExtractor.classify(cur, ex).name()
                            .equals(str(expect, "state")),
                        ReplyExtractor.classify(cur, ex).name());
                }
            } else if (type.equals("sequence")) {
                ReplyExtractor.Snapshot base = snap(obj(c.get("baseline")));
                ReplyExtractor.CompletionTracker tracker =
                    new ReplyExtractor.CompletionTracker(3);
                int completeAt = -1;
                ReplyExtractor.Snapshot last = null;
                ReplyExtractor.Result lastEx = null;
                List<Object> polls = arr(c.get("polls"));
                for (int i = 0; i < polls.size(); i++) {
                    last = snap(obj(polls.get(i)));
                    lastEx = ReplyExtractor.extract(base, last, sent);
                    if (tracker.feed(last, lastEx) && completeAt < 0) {
                        completeAt = i;
                    }
                }
                check(name + " completeAt",
                    completeAt == num(expect, "completeAt"),
                    "completeAt=" + completeAt);
                if (expect.containsKey("state")) {
                    check(name + " state",
                        ReplyExtractor.classify(last, lastEx).name()
                            .equals(str(expect, "state")),
                        ReplyExtractor.classify(last, lastEx).name());
                }
            } else if (type.equals("baseline")) {
                ReplyExtractor.QuietBaseline quiet =
                    new ReplyExtractor.QuietBaseline();
                int quietAt = -1;
                List<Object> polls = arr(c.get("polls"));
                for (int i = 0; i < polls.size(); i++) {
                    if (quiet.feed(snap(obj(polls.get(i)))) != null
                            && quietAt < 0) {
                        quietAt = i;
                    }
                }
                check(name + " quietAt",
                    quietAt == num(expect, "quietAt"),
                    "quietAt=" + quietAt);
            } else if (type.equals("link")) {
                boolean hasTeam = !expect.containsKey("hasTeam")
                    || bool(expect, "hasTeam");
                String decision = c.containsKey("current")
                    ? ReplyExtractor.landedDecision(
                        str(c, "stored"), str(c, "current"),
                        num(c, "elapsedMs")).name()
                    : ReplyExtractor.linkDecision(
                        str(c, "stored"), hasTeam).name();
                check(name + " decision",
                    decision.equals(str(expect, "decision")),
                    decision);
            } else {
                check(name, false, "unknown type " + type);
            }
        } catch (Throwable t) {
            check(name, false, "threw " + t);
        }
    }

    static ReplyExtractor.Snapshot snap(Map<String, Object> m) {
        ReplyExtractor.Snapshot s = new ReplyExtractor.Snapshot();
        if (m == null) return s;
        s.msgCount = num(m, "msgCount");
        s.pageText = str(m, "pageText");
        for (Object a : arr(m.get("assistant"))) {
            s.assistant.add(String.valueOf(a));
        }
        for (Object a : arr(m.get("alt"))) {
            s.altAssistant.add(String.valueOf(a));
        }
        for (Object a : arr(m.get("blocks"))) {
            s.blocks.add(String.valueOf(a));
        }
        s.candCount = m.containsKey("cand") ? num(m, "cand") : -1;
        s.unknownCount = m.containsKey("unknown")
            ? num(m, "unknown") : -1;
        s.usersCount = m.containsKey("users") ? num(m, "users") : -1;
        s.mainFound = m.containsKey("main") ? num(m, "main") : -1;
        s.streaming = m.containsKey("streaming") ? num(m, "streaming") : -1;
        s.composerEnabled = m.containsKey("composerEnabled")
            ? num(m, "composerEnabled") : -1;
        s.sendEnabled = m.containsKey("sendEnabled")
            ? num(m, "sendEnabled") : -1;
        s.approval = bool(m, "approval");
        s.login = bool(m, "login");
        return s;
    }

    static void unitAsserts() throws Exception {
        // v38 self-test pure helpers.
        check("selftest clean reply",
            SelfTest.identityProblem("javri",
                java.util.List.of("javri", "furi"),
                "I'm javri, your building partner.").isEmpty(), "");
        check("selftest swapped identity",
            SelfTest.identityProblem("javri",
                java.util.List.of("javri", "furi"),
                "I'm furi, here in znodeTest.").contains("swapped"), "");
        check("selftest history rejected",
            SelfTest.looksLikeHistory(
                "Unread chats\nUser message: hi\nold briefing"), "");
        check("selftest excerpt redacts link",
            SelfTest.excerpt("see https://example.com/secret?x=1 now", 60)
                .equals("see [link] now"),
            SelfTest.excerpt("see https://example.com/secret?x=1 now", 60));
        check("selftest extract codes only",
            SelfTest.extractCodes(
                "engine extract slot1 baselineCount=0 "
                + "rejectReason=main-url-poll chat secret", 8)
                .toString().contains("rejectReason=main-url-poll"), "");
        check("selftest summary",
            SelfTest.summaryLine(7, 8).equals("7/8 passed"), "");
        // v42 Phase 4 pure helpers: search + backup secret guard.
        check("fts query terms",
            DataDb.ftsQuery("hello znode-test!").equals(
                "\"hello\"* \"znode\"* \"test\"*"),
            DataDb.ftsQuery("hello znode-test!"));
        check("fts query empty", DataDb.ftsQuery("!!!").isEmpty(), "");
        check("search snippet around hit",
            DataDb.snippet("alpha beta gamma delta", "gamma")
                .contains("gamma"), DataDb.snippet(
                    "alpha beta gamma delta", "gamma"));
        check("backup secret keys",
            BackupData.isSecretKey("cookie")
                && BackupData.isSecretKey("sessionUrl")
                && BackupData.isSecretKey("pendingJob")
                && !BackupData.isSecretKey("name")
                && !BackupData.isSecretKey("timeline"), "");
        check("backup validate null",
            !BackupData.validate(null).isEmpty(), "");
        check("selftest summary 11",
            SelfTest.summaryLine(11, 11).equals("11/11 passed"), "");

        // v43 export: nested secrets stripped/redacted, word
        // mentions kept (v42 dry-check false positive).
        org.json.JSONObject nested = new org.json.JSONObject(
            "{\"name\":\"znodeTest\",\"note\":\"No passwords or cookies\""
            + ",\"teams\":[{\"name\":\"T\",\"sessionUrl\":\"https://muse.ai/thread/abc\""
            + ",\"timeline\":[{\"text\":\"see muse.ai/thread/xyz-123 and token=abc123456\"}"
            + ",{\"text\":\"we talked about password safety\"}]}]"
            + ",\"settings\":{\"restoreLastSession\":true,"
            + "\"auth\":{\"cookie\":\"session=zzz\"}}}");
        Object cleaned = BackupData.stripSecrets(nested);
        String cleanedText = String.valueOf(cleaned);
        check("export nested secret keys stripped",
            !cleanedText.contains("sessionUrl")
            && !cleanedText.contains("session=zzz")
            && !cleanedText.contains("\"auth\""), cleanedText);
        check("export secret values redacted",
            !cleanedText.contains("thread/xyz")
            && !cleanedText.contains("abc123456")
            && cleanedText.contains("[removed from backup]"),
            cleanedText);
        check("export word mentions kept, no false secret",
            cleanedText.contains("No passwords or cookies")
            && cleanedText.contains("password safety")
            && cleanedText.contains("restoreLastSession")
            && !BackupData.containsSecrets(cleaned), cleanedText);
        check("export containsSecrets detects nested",
            BackupData.containsSecrets(nested), "");
        check("backup author not secret",
            !BackupData.isSecretKey("author")
            && BackupData.isSecretKey("threadId")
            && BackupData.isSecretKey("apiKey"), "");
        // v43 Phase 5 pure logic.
        check("task lifecycle normalize",
            TeamPower.normalizeTaskStatus("doing").equals("working")
            && TeamPower.normalizeTaskStatus("todo").equals("queued")
            && TeamPower.nextTaskStatus("blocked").equals("working")
            && !TeamPower.taskOpen("done"), "");
        java.util.Map<Integer,String> roles = new java.util.LinkedHashMap<>();
        roles.put(1, "builder · app"); roles.put(2, "designer · ui");
        check("role suggestion designer",
            TeamPower.suggestSlots("design review please", roles)
                .equals(java.util.List.of(2)),
            TeamPower.suggestSlots("design review please", roles).toString());
        check("broadcast queue selected only",
            TeamPower.broadcastQueue(java.util.List.of(1,2,3),
                java.util.Set.of(3,1)).equals(java.util.List.of(1,3)), "");
        check("charter roles manager",
            TeamPower.charterRoles(
                java.util.Map.of(1,"javri",2,"furi"), roles, 1)
                .contains("javri — builder · app (manager)"), "");
        check("summary prompt no invent",
            TeamPower.summaryPrompt("T","q?",
                java.util.Map.of("javri","a","furi","b"))
                .contains("Do not invent"), "");
        check("file forward targets exclude source",
            TeamPower.forwardTargets(java.util.List.of(1,2,3), 2)
                .equals(java.util.List.of(1,3)), "");
        check("scheduled due honest",
            TeamPower.scheduledDue(1000, 2000, "queued")
            && !TeamPower.scheduledDue(3000, 2000, "queued")
            && TeamPower.scheduledLabel(1000, 2000)
                .contains("znode is open"), "");
        check("selftest summary 13",
            SelfTest.summaryLine(13, 13).equals("13/13 passed"), "");
        // v44 Phase 6 pure helpers.
        check("phase6 pin hash verify",
            Phase6.validPin("1234") && !Phase6.validPin("12a4")
            && Phase6.pinMatches("salt", Phase6.pinHash("salt", "1234"), "1234")
            && !Phase6.pinMatches("salt", Phase6.pinHash("salt", "1234"), "9999"), "");
        check("phase6 lock timing",
            Phase6.shouldLock(true, 0, 1000, 60000)
            && !Phase6.shouldLock(true, 1000, 2000, 60000)
            && Phase6.shouldLock(true, 1000, 100000, 60000)
            && !Phase6.shouldLock(false, 0, 1000, 0), "");
        check("phase6 quiet wrap midnight",
            Phase6.inQuietHours(23, 22, 7) && Phase6.inQuietHours(3, 22, 7)
            && !Phase6.inQuietHours(12, 22, 7)
            && !Phase6.inQuietHours(13, 13, 13), "");
        check("phase6 bangla core string",
            Phase6.t("bn", "app_lock").length() > 0
            && !"app_lock".equals(Phase6.t("bn", "app_lock"))
            && "App lock".equals(Phase6.t("en", "app_lock")), "");
        check("phase6 health labels",
            "profile ready".equals(Phase6.healthLabel(true, true, false))
            && "check identity".equals(Phase6.healthLabel(true, true, true))
            && "empty slot".equals(Phase6.healthLabel(false, false, false)), "");
        check("phase6 format bytes",
            "1.5 KB".equals(Phase6.formatBytes(1536))
            && "512 B".equals(Phase6.formatBytes(512)), "");
        check("selftest summary 16",
            SelfTest.summaryLine(16, 16).equals("16/16 passed"), "");
        // v45 Phase 7 tester-simulation fixtures. Each check
        // exercises the real decision helper wired into the app
        // (Phase7), simulating the outsider/tester scenario.
        // Fresh install: no agents, guide unseen -> onboarding.
        check("phase7 fresh install shows onboarding",
            "show".equals(Phase7.onboardingAction(false, false)), "");
        // Update from v44 with agents: never nagged with guide.
        check("phase7 existing user not nagged",
            "mark-seen-existing".equals(
                Phase7.onboardingAction(false, true)), "");
        check("phase7 onboarding seen stays hidden",
            "hidden".equals(Phase7.onboardingAction(true, false))
            && "hidden".equals(Phase7.onboardingAction(true, true)),
            "");
        // Dev diagnostics hidden in normal Settings.
        check("phase7 dev diagnostics hidden normal",
            !Phase7.devDiagnosticsVisible(false)
            && Phase7.devDiagnosticsVisible(true), "");
        // Low RAM: below critical nothing, critical clears
        // cache only, UI-hidden also frees WebView memory.
        check("phase7 low ram thresholds",
            Phase7.lowRamAction(0) == 0
            && Phase7.lowRamAction(14) == 0
            && Phase7.lowRamAction(15) == 1
            && Phase7.lowRamAction(20) == 3
            && Phase7.lowRamAction(80) == 3, "");
        // Delete team mid-round cancels only its waiting slot.
        check("phase7 delete team mid-round cancels waiting",
            Phase7.deleteTeamCancelSlot("t1", "t1", 2, 6) == 2
            && Phase7.deleteTeamDropsJob("t1", "t1"), "");
        check("phase7 delete other team cancels nobody",
            Phase7.deleteTeamCancelSlot("t1", "t2", 2, 6) == 0
            && !Phase7.deleteTeamDropsJob("t1", "t2"), "");
        check("phase7 delete team invalid waiting slot safe",
            Phase7.deleteTeamCancelSlot("t1", "t1", 0, 6) == 0
            && Phase7.deleteTeamCancelSlot("t1", "t1", 7, 6) == 0
            && Phase7.deleteTeamDropsJob("t1", "t1"), "");
        // Process death: orphaned headless job cleared, no resend;
        // live same job untouched; legacy keeps its own checks.
        check("phase7 process death orphan no resend",
            "orphan-clear-no-resend".equals(
                Phase7.processDeathAction("headless", false, false))
            && "orphan-clear-no-resend".equals(
                Phase7.processDeathAction("headless", true, false)),
            "");
        check("phase7 process live round untouched",
            "live".equals(
                Phase7.processDeathAction("headless", true, true))
            && "legacy-check".equals(
                Phase7.processDeathAction("legacy", false, false)),
            "");
        // Update v44 -> v45 verified; same/older refused first.
        check("phase7 update v44 to v45 verified",
            "verified".equals(
                Phase7.updateInstallDecision(44, 45, true, 1))
            && "verified".equals(
                Phase7.updateInstallDecision(44, 45, true, 0)), "");
        check("phase7 update not newer refused",
            "not-newer".equals(
                Phase7.updateInstallDecision(45, 45, true, 1))
            && "not-newer".equals(
                Phase7.updateInstallDecision(45, 44, false, -1)), "");
        check("phase7 update signer then sha refused",
            "signer-mismatch".equals(
                Phase7.updateInstallDecision(44, 45, false, -1))
            && "sha256-mismatch".equals(
                Phase7.updateInstallDecision(44, 45, true, -1)), "");
        // Rollback honesty: downgrade is not install-over.
        check("phase7 rollback decision honest",
            "install-over".equals(Phase7.rollbackDecision(44, 45))
            && "same-version-no-install".equals(
                Phase7.rollbackDecision(45, 45))
            && "downgrade-needs-uninstall-loses-logins".equals(
                Phase7.rollbackDecision(45, 44)), "");
        check("phase7 rollback note warns logins + backup",
            Phase7.rollbackNote().contains("never uninstall first")
            && Phase7.rollbackNote().contains("Export backup")
            && Phase7.rollbackNote().contains("sign in"), "");
        // Offline: plain message, no silent queue promise.
        check("phase7 offline message plain",
            Phase7.offlineMessage().equals(
                "No connection. Check your internet and try again."),
            Phase7.offlineMessage());
        // Logged-out page classified, never treated as a reply.
        ReplyExtractor.Snapshot loggedOut =
            new ReplyExtractor.Snapshot();
        loggedOut.login = true;
        loggedOut.pageText = "Log in to Muse";
        check("phase7 logged-out classified not reply",
            ReplyExtractor.classify(loggedOut,
                ReplyExtractor.extract(
                    new ReplyExtractor.Snapshot(), loggedOut, "hi"))
                == ReplyExtractor.PageState.LOGGED_OUT, "");
        // Migration / re-login honesty labels.
        check("phase7 migration honesty labels",
            "legacy only \u2014 migrate for team engine".equals(
                Phase7.migrationLabel(true, false, false))
            && "check identity".equals(
                Phase7.migrationLabel(true, true, true))
            && "profile ready".equals(
                Phase7.migrationLabel(true, true, false))
            && "empty slot".equals(
                Phase7.migrationLabel(false, false, false)), "");
        // v39 canary: no-<main> real page passes; login/main-url fail.
        check("canary no-main page passes",
            ReplyExtractor.canaryFailure(
                "https://muse.ai/thread/abc-123", "/thread/abc-123",
                true, 0, false, false) == null, "");
        check("canary thread/new passes",
            ReplyExtractor.canaryFailure(
                "https://muse.ai/thread/new", "/thread/new",
                true, 0, false, false) == null, "");
        check("canary login page fails",
            "login-marker".equals(ReplyExtractor.canaryFailure(
                "https://muse.ai/thread/abc-123", "/thread/abc-123",
                false, -1, true, false)), "");
        check("canary main url fails",
            "not-team-session-url".equals(ReplyExtractor.canaryFailure(
                "https://muse.ai/", "/", true, 0, false, false)), "");
        check("canary non-thread path fails",
            "not-thread-path".equals(ReplyExtractor.canaryFailure(
                "https://muse.ai/thread/abc-123", "/settings",
                true, 0, false, false)), "");
        check("canary composer draft fails",
            "composer-not-empty".equals(ReplyExtractor.canaryFailure(
                "https://muse.ai/thread/abc-123", "/thread/abc-123",
                true, 5, false, false)), "");
        check("canary identity mismatch fails",
            "identity-mismatch".equals(ReplyExtractor.canaryFailure(
                "https://muse.ai/thread/abc-123", "/thread/abc-123",
                true, 0, false, true)), "");
        check("dom inventory codes",
            ReplyExtractor.domInventory(0, 2, 1, 3, 1).equals(
                "dom mainCount=0 ariaAssistant=2 ariaUser=1 "
                + "ariaMessage=3 composer=1"),
            ReplyExtractor.domInventory(0, 2, 1, 3, 1));
        check("selftest dom codes in report",
            SelfTest.extractCodes(
                "engine canary slot1 dom mainCount=0 ariaAssistant=0 "
                + "ariaUser=0 ariaMessage=0 composer=1", 8)
                .toString().contains("mainCount=0"), "");
        // v40 link repair: main abort pre-send repairs once.
        check("repair main abort pre-send",
            ReplyExtractor.shouldRepairMainAbort(false, false, true,
                "https://muse.ai/"), "");
        check("repair non-thread abort pre-send",
            ReplyExtractor.shouldRepairMainAbort(false, false, true,
                "https://muse.ai/settings"), "");
        check("no repair after send",
            !ReplyExtractor.shouldRepairMainAbort(true, false, true,
                "https://muse.ai/"), "");
        check("no repair twice",
            !ReplyExtractor.shouldRepairMainAbort(false, true, true,
                "https://muse.ai/"), "");
        check("no repair without team",
            !ReplyExtractor.shouldRepairMainAbort(false, false, false,
                "https://muse.ai/"), "");
        check("no repair inside thread",
            !ReplyExtractor.shouldRepairMainAbort(false, false, true,
                "https://muse.ai/thread/abc-123"), "");
        check("repair message charter wins",
            ReplyExtractor.repairMessage("hi", "charter\n\nhi")
                .equals("charter\n\nhi"), "");
        check("repair message fallback",
            ReplyExtractor.repairMessage("hi", "").equals("hi"), "");
        check("controls inventory codes",
            ReplyExtractor.controlsInventory(17, 0, 0).equals(
                "controls=17 chatsOpen=0 newSideChat=0"),
            ReplyExtractor.controlsInventory(17, 0, 0));
        check("selftest controls codes in report",
            SelfTest.extractCodes(
                "engine headless slot1 code=chats-open-not-found "
                + "controls=17 chatsOpen=0 newSideChat=0", 8)
                .toString().contains("chatsOpen=0"), "");
        // Downloads filename sanitise + cap.
        check("sanitize path traversal",
            Downloads.sanitizeName("../../etc/passwd")
                .equals("_.._etc_passwd"),
            Downloads.sanitizeName("../../etc/passwd"));
        check("sanitize leading dots",
            Downloads.sanitizeName("...hidden.apk").equals("hidden.apk"),
            Downloads.sanitizeName("...hidden.apk"));
        check("sanitize control+bidi",
            Downloads.sanitizeName("a\u0007b\u202Eexe.apk")
                .equals("a_b_exe.apk"),
            Downloads.sanitizeName("a\u0007b\u202Eexe.apk"));
        check("sanitize empty", Downloads.sanitizeName("...")
            .equals("download"), Downloads.sanitizeName("..."));
        String longName = "x".repeat(200) + ".apk";
        String capped = Downloads.sanitizeName(longName);
        check("sanitize cap keeps ext",
            capped.length() == 120 && capped.endsWith(".apk"), capped);
        String noExt = Downloads.ensureExtension("y".repeat(130),
            "application/vnd.android.package-archive");
        check("ensureExtension cap keeps .apk",
            noExt.length() <= 120 && noExt.endsWith(".apk"), noExt);
        check("size cap is 100MB",
            Downloads.MAX_BYTES == 100L * 1024 * 1024,
            String.valueOf(Downloads.MAX_BYTES));

        // Dev diagnostics: inventory counts present, no content.
        ReplyExtractor.Snapshot invSnap = new ReplyExtractor.Snapshot();
        invSnap.assistant.add("Secret reply text");
        invSnap.invAriaAssistant = 2; invSnap.invAriaUser = 1;
        invSnap.invAriaMessage = 3; invSnap.invRoleLog = 1;
        invSnap.invRoleArticle = 4; invSnap.invTestIdMessage = 5;
        invSnap.invMessageClass = 6; invSnap.invMainTextLen = 1234;
        invSnap.composerPresent = 1; invSnap.streaming = 0;
        ReplyExtractor.Result invEx = ReplyExtractor.extract(
            new ReplyExtractor.Snapshot(), invSnap, "hi");
        check("devDiag inventory counts",
            invEx.devDiag().contains("invAriaAssistant=2")
                && invEx.devDiag().contains("invRoleLog=1")
                && invEx.devDiag().contains("invMainTextLen=1234")
                && invEx.devDiag().contains("composerPresent=1"),
            invEx.devDiag());
        check("devDiag no content",
            !invEx.devDiag().contains("Secret")
                && !invEx.diag().contains("Secret"),
            invEx.devDiag());

        // UpdateCheck release-note SHA-256 extraction.
        String h1 = "a".repeat(64), h2 = "0123456789abcdef".repeat(4);
        check("sha labelled",
            invokeExpected("notes\nSHA-256: " + h1 + "\nmore").equals(h1),
            invokeExpected("notes\nSHA-256: " + h1));
        check("sha single unlabelled",
            invokeExpected("hash " + h2).equals(h2),
            invokeExpected("hash " + h2));
        check("sha ambiguous unlabelled ignored",
            invokeExpected(h1 + " and " + h2).isEmpty(),
            invokeExpected(h1 + " and " + h2));
        check("sha labelled wins over fingerprint",
            invokeExpected("signer " + h2 + "\nSHA256 " + h1).equals(h1),
            invokeExpected("signer " + h2 + "\nSHA256 " + h1));
        check("sha none", invokeExpected("no hash here").isEmpty(), "");
        check("fingerprint format",
            invokeFormat("ab12cd").equals("AB:12:CD"),
            invokeFormat("ab12cd"));
    }

    // expectedSha256/formatFingerprint are package-private; reflect
    // so the harness stays outside the app package.
    static String invokeExpected(String notes) throws Exception {
        java.lang.reflect.Method m = UpdateCheck.class
            .getDeclaredMethod("expectedSha256", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, notes);
    }

    static String invokeFormat(String hex) throws Exception {
        java.lang.reflect.Method m = UpdateCheck.class
            .getDeclaredMethod("formatFingerprint", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, hex);
    }

    // ---- tiny JSON reader (objects/arrays/strings/nums/bools) ----
    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }
    @SuppressWarnings("unchecked")
    static List<Object> arr(Object o) {
        return o instanceof List ? (List<Object>) o : List.of();
    }
    static String str(Map<String, Object> m, String k) {
        Object v = m == null ? null : m.get(k);
        return v == null ? "" : String.valueOf(v);
    }
    static int num(Map<String, Object> m, String k) {
        Object v = m == null ? null : m.get(k);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }
    static boolean bool(Map<String, Object> m, String k) {
        Object v = m == null ? null : m.get(k);
        return v instanceof Boolean && (Boolean) v;
    }

    static final class Json {
        private final String s;
        private int i;
        Json(String s) { this.s = s; }
        Object parse() { Object v = value(); ws(); return v; }
        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }
        private Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    String k = (String) value();
                    ws(); i++; // ':'
                    m.put(k, value());
                    ws();
                    if (s.charAt(i++) == '}') return m;
                }
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i++) == ']') return l;
                }
            }
            if (c == '"') {
                i++;
                StringBuilder sb = new StringBuilder();
                while (s.charAt(i) != '"') {
                    char ch = s.charAt(i++);
                    if (ch == '\\') {
                        char e = s.charAt(i++);
                        switch (e) {
                            case 'n': sb.append('\n'); break;
                            case 't': sb.append('\t'); break;
                            case 'r': sb.append('\r'); break;
                            case 'u':
                                sb.append((char) Integer.parseInt(
                                    s.substring(i, i + 4), 16));
                                i += 4;
                                break;
                            default: sb.append(e);
                        }
                    } else sb.append(ch);
                }
                i++;
                return sb.toString();
            }
            int start = i;
            while (i < s.length()
                    && ",}] \t\n\r".indexOf(s.charAt(i)) < 0) i++;
            String tok = s.substring(start, i);
            if (tok.equals("true")) return Boolean.TRUE;
            if (tok.equals("false")) return Boolean.FALSE;
            if (tok.equals("null")) return null;
            return Double.parseDouble(tok);
        }
    }
}
