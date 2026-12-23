import com.shafayat.javrimulti.Downloads;
import com.shafayat.javrimulti.SelfTest;
import com.shafayat.javrimulti.ReplyExtractor;
import com.shafayat.javrimulti.UpdateCheck;
import com.shafayat.javrimulti.DataDb;
import com.shafayat.javrimulti.BackupData;
import com.shafayat.javrimulti.TeamPower;
import com.shafayat.javrimulti.Phase6;
import com.shafayat.javrimulti.Phase7;
import com.shafayat.javrimulti.Theme;
import com.shafayat.javrimulti.V47;
import com.shafayat.javrimulti.V49;
import com.shafayat.javrimulti.V50;
import com.shafayat.javrimulti.DownloadPolicy;
import com.shafayat.javrimulti.TapCapture;
import com.shafayat.javrimulti.V53;
import com.shafayat.javrimulti.V54;
import com.shafayat.javrimulti.V55;
import com.shafayat.javrimulti.V56;
import com.shafayat.javrimulti.V58;
import com.shafayat.javrimulti.MuseWebEngine;
import com.shafayat.javrimulti.UsageNav;
import com.shafayat.javrimulti.NavigationStack;
import com.shafayat.javrimulti.IdentityCapture;
import com.shafayat.javrimulti.TeamJobCoordinator;
import com.shafayat.javrimulti.BridgeHookBuilders;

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
        // v46: language setting removed (English only); theme
        // modes normalise, legacy "light" becomes Nord.
        check("v46 theme mode normalize",
            "nord".equals(Theme.normalizeMode("light"))
            && "nord".equals(Theme.normalizeMode("nord"))
            && "dark".equals(Theme.normalizeMode("dark"))
            && "system".equals(Theme.normalizeMode("system"))
            && "dark".equals(Theme.normalizeMode("bogus"))
            && "dark".equals(Theme.normalizeMode(null)), "");
        check("v46 system theme resolves dark/nord",
            "dark".equals(Theme.resolveMode("system", true))
            && "nord".equals(Theme.resolveMode("system", false))
            && "nord".equals(Theme.resolveMode("light", true))
            && "dark".equals(Theme.resolveMode("dark", false)), "");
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
        // v46 full-audit fixtures.
        check("v46 both palettes contrast ok",
            Theme.allPalettesOk(), "");
        Theme.apply("nord");
        check("v46 nord text on bg contrast",
            Theme.contrastRatio(Theme.TEXT, Theme.BG) >= 4.5
            && Theme.contrastRatio(Theme.MUTED, Theme.CARD) >= 4.5
            && Theme.contrastRatio(Theme.ON_SOFT, Theme.ACCENT_SOFT) >= 4.5
            && Theme.BG == 0xFFECEFF4 && Theme.TEXT == 0xFF2E3440, "");
        Theme.apply("dark");
        check("v46 dark text on bg contrast",
            Theme.contrastRatio(Theme.TEXT, Theme.BG) >= 4.5
            && Theme.contrastRatio(Theme.ON_ACCENT, Theme.ACCENT) >= 4.5
            && Theme.contrastRatio(0xFFFFFFFF, 0xFFFFFFFF) == 1.0, "");
        check("v46 pin lockout brake",
            Phase6.pinLockoutMs(4, 1000, 1000) == 0
            && Phase6.pinLockoutMs(5, 1000, 1000) == 30000
            && Phase6.pinLockoutMs(5, 1000, 31000) == 0
            && Phase6.pinLockoutMs(99, 0, 0) == 0, "");
        check("v46 shortcut label never empty",
            "Team".equals(Phase6.shortcutLabel("", "Team"))
            && "znode".equals(Phase6.shortcutLabel(null, null))
            && "javri".equals(Phase6.shortcutLabel(" javri ", "Team")), "");
        check("v46 like pattern escapes wildcards",
            "%\\%%".equals(DataDb.likePattern("%"))
            && "%a\\_b%".equals(DataDb.likePattern("A_B")), 
            DataDb.likePattern("%"));

        // v47 root-fix pure logic.
        check("v47 nav settings downloads back",
            "about".equals(V47.navBack(V47.navPush(V47.navPush(
                java.util.List.of("slots"), "about"), "downloads"))), "");
        check("v47 nav revisit pops no loop",
            V47.navPush(java.util.List.of("slots", "about", "downloads"),
                "about").equals(java.util.List.of("slots", "about")), "");
        check("v47 nav root back exits",
            V47.navBack(java.util.List.of("slots")) == null, "");
        check("v47 return target resolve",
            "team:x".equals(V47.resolveReturn("team:x", "slots", ""))
            && "slots".equals(V47.resolveReturn("bogus", "slots", ""))
            && "team:y".equals(V47.resolveReturn("", "team", "y")), "");
        check("v47 generation stale rejected",
            V47.generationLive(3, 3, true, false)
            && !V47.generationLive(2, 3, true, false)
            && !V47.generationLive(3, 3, false, false)
            && !V47.generationLive(3, 3, true, true), "");
        check("v47 usage staleness 60m",
            !V47.usageStale(29, 1000000, 1000000 + 59L*60000)
            && V47.usageStale(29, 1000000, 1000000 + 60L*60000)
            && V47.usageStale(-1, 1000000, 1000000), "");
        check("v47 usage age label",
            "29% \u00b7 2h".equals(V47.usageAgeLabel(29, 1000,
                1000 + 2L*3600000, false, false))
            && V47.usageAgeLabel(29, 1000, 2000, true, false)
                .contains("updating")
            && V47.usageAgeLabel(-1, 0, 1000, false, true)
                .contains("failed"), V47.usageAgeLabel(29,1000,7201000,false,false));
        check("v47 usage click allowlist",
            V47.usageClickAllowed("more", "More")
            && V47.usageClickAllowed("settings", "Settings")
            && V47.usageClickAllowed("usage", "Weekly usage")
            && !V47.usageClickAllowed("usage", "Billing")
            && !V47.usageClickAllowed("settings", "Manage plan")
            && !V47.usageClickAllowed("more", "Upgrade")
            && !V47.usageClickAllowed("usage", "Approve"), "");
        check("v47 bubble width container",
            V47.bubbleMaxWidth(1000, 2000) == 780
            && V47.bubbleMaxWidth(1000, 560) == 560
            && V47.bubbleMaxWidth(0, 560) == 560, "");
        check("v47 lock internal nav no relock",
            !V47.lockDue(true, 1000, 5000, 6000, 0, 5500)
            && V47.lockDue(true, 1000, 500, 100000, 60000, 0)
            && !V47.lockDue(true, 1000, 5000, 100000, 60000, 0)
            && !V47.lockDue(false, 0, 0, 100000, 0, 0), "");
        check("v47 download retry target",
            V47.downloadRetrySlot(2, false, 6) == 2
            && V47.downloadRetrySlot(0, true, 6) == 0
            && V47.downloadRetrySlot(6, true, 6) == 0
            && V47.downloadRetrySlot(9, false, 6) == 0, "");
        check("v47 scheduled due and wake",
            V47.scheduledDue(1000, 2000, "queued")
            && !V47.scheduledDue(3000, 2000, "queued")
            && V47.scheduledWakeMs(32000, 2000) == 30000
            && V47.scheduledWakeMs(0, 2000) == 60000, "");
        check("v47 notify suppression",
            V47.notifySuppress(true, true, false)
            && V47.notifySuppress(true, false, false)
            && !V47.notifySuppress(true, false, true)
            && !V47.notifySuppress(false, false, false), "");
        check("v47 search debounce budget",
            V47.searchShouldRun("team", 0, 1000, 250)
            && !V47.searchShouldRun("t", 0, 1000, 250)
            && V47.searchWithinBudget(100, 3000)
            && !V47.searchWithinBudget(4000, 3000), "");
        check("v48 restore target empty falls home",
            "https://muse.ai".equals(V47.restoreTarget("", true))
            && "https://muse.ai".equals(V47.restoreTarget(null, true))
            && "https://muse.ai/thread/abc".equals(
                V47.restoreTarget("https://muse.ai/thread/abc", true))
            && "https://muse.ai".equals(V47.restoreTarget(
                "https://muse.ai/thread/abc", false))
            && "https://muse.ai".equals(
                V47.restoreTarget("about:blank", true)), "");
        check("v48 usage backoff manual bypass",
            V47.usageBackoff(1000000, 1000000 + 60000, false)
            && !V47.usageBackoff(1000000, 1000000 + 60000, true)
            && !V47.usageBackoff(1000000, 1000000 + 31L*60000, false)
            && !V47.usageBackoff(0, 1000000, false), "");
        check("v47 dirty rebuild control",
            !V47.shouldRebuild("a", "a", false)
            && V47.shouldRebuild("a", "b", false)
            && V47.shouldRebuild("a", "a", true), "");
        check("v47 contrast pairs dark nord",
            Theme.contrastRatio(0xFF5E5E74, 0xFF17171F) >= 2.4
            && Theme.contrastRatio(0xFF56566A, 0xFF17171F) >= 2.2
            && Theme.contrastRatio(0xFF7B8CA3, 0xFFFFFFFF) >= 2.4
            && Theme.contrastRatio(0xFF8494AC, 0xFFFFFFFF) >= 2.2
            && Theme.contrastRatio(0xFFFFA8A8, 0xFF3A2028) >= 3.0
            && Theme.contrastRatio(0xFF8E2434, 0xFFF2D7DA) >= 3.0, "");
        check("v49 warm cap and evictions",
            V49.warmCap(8192, false) == 3
            && V49.warmCap(4096, false) == 2
            && V49.warmCap(8192, true) == 2
            && V49.warmEvictions(java.util.Arrays.asList(1,2,3,4), 3, 4)
                .equals(java.util.Collections.singletonList(1))
            && V49.warmEvictions(java.util.Arrays.asList(1,2,3,4), 2, 1)
                .equals(java.util.Arrays.asList(2,3))
            && V49.warmEvictions(java.util.Arrays.asList(1,2), 3, 2)
                .isEmpty(), "");
        check("v49 warm reusable guard",
            V49.warmReusable(1, 5, true, 1, 5)
            && !V49.warmReusable(1, 5, true, 2, 5)
            && !V49.warmReusable(1, 5, true, 1, 6)
            && !V49.warmReusable(1, 5, false, 1, 5), "");
        check("v49 usage drawer sheet stages",
            V49.STAGE_SETTINGS_SHEET.equals(V49.usageNextStage(
                V49.STAGE_DRAWER, "more", false, false))
            && V49.STAGE_SETTINGS_SHEET.equals(V49.usageNextStage(
                V49.STAGE_SETTINGS_SHEET, "settings", false, false))
            && V49.STAGE_USAGE_SCROLL.equals(V49.usageNextStage(
                V49.STAGE_SETTINGS_SHEET, "settings", true, false))
            && V49.STAGE_USAGE_SCROLL.equals(V49.usageNextStage(
                V49.STAGE_USAGE_SCROLL, "scroll-sheet", true, false))
            && V49.STAGE_PARSE.equals(V49.usageNextStage(
                V49.STAGE_USAGE_SCROLL, "scroll-sheet", true, true))
            && "settings".equals(V49.usageClickStage(
                V49.STAGE_SETTINGS_SHEET))
            && "not-found@settings-sheet".equals(
                V49.usageFailCode(V49.STAGE_SETTINGS_SHEET)), "");
        check("v49 chat candidate rejected sheet parse",
            V49.isChatCandidateText("Assistant message: usage auto")
            && V49.isChatCandidateText("User message: weekly limit")
            && !V49.isChatCandidateText(
                "Weekly limit resets on Dec 28 37% used")
            && V49.usageParseAccepted(true, true, 37)
            && !V49.usageParseAccepted(true, false, 37)
            && V49.usageParseAccepted(false, false, 37)
            && !V49.usageParseAccepted(false, false, 101), "");
        check("v49 hook frame dedupe backoff",
            V49.hookFrameShouldLog(false)
            && !V49.hookFrameShouldLog(true)
            && V49.hookFrameIntervalMs(0) == 4000L
            && V49.hookFrameIntervalMs(5) == 15000L
            && V49.hookFrameIntervalMs(20) == 30000L, "");
        check("v50 trim severity keeps warm unless severe",
            !V50.trimDropsWarm(V50.TRIM_RUNNING_MODERATE, false)
            && !V50.trimDropsWarm(V50.TRIM_RUNNING_LOW, false)
            && !V50.trimDropsWarm(V50.TRIM_UI_HIDDEN, false)
            && !V50.trimDropsWarm(V50.TRIM_BACKGROUND, false)
            && V50.trimDropsWarm(V50.TRIM_RUNNING_CRITICAL, false)
            && V50.trimDropsWarm(V50.TRIM_MODERATE, false)
            && V50.trimDropsWarm(V50.TRIM_COMPLETE, false)
            && V50.trimDropsWarm(V50.TRIM_UI_HIDDEN, true), "");
        check("v50 preload immediate sequential capped",
            V50.PRELOAD_DELAY_MS <= 1000L
            && V50.preloadNext(1, 3, 1, 0,
                java.util.Arrays.asList(1, 2),
                new java.util.HashSet<>(
                    java.util.Arrays.asList(1))) == 2
            && V50.preloadNext(1, 3, 1, 2,
                java.util.Arrays.asList(1, 2),
                new java.util.HashSet<>(
                    java.util.Arrays.asList(1))) == 0
            && V50.preloadNext(1, 2, 2, 0,
                java.util.Arrays.asList(1, 2),
                new java.util.HashSet<>(
                    java.util.Arrays.asList(1))) == 0
            && V50.preloadNext(1, 3, 2, 0,
                java.util.Arrays.asList(1, 2),
                new java.util.HashSet<>(
                    java.util.Arrays.asList(1, 2))) == 0, "");
        check("v50 switch outcome overlay poster",
            V50.SWITCH_HIT.equals(V50.switchOutcome(true, true))
            && V50.SWITCH_WARMING.equals(
                V50.switchOutcome(true, false))
            && V50.SWITCH_MISS.equals(
                V50.switchOutcome(false, false))
            && !V50.switchShowsOverlay(V50.SWITCH_HIT)
            && !V50.switchShowsOverlay(V50.SWITCH_WARMING)
            && V50.switchShowsOverlay(V50.SWITCH_MISS)
            && V50.switchShowsPoster(V50.SWITCH_WARMING, true)
            && V50.switchShowsPoster(V50.SWITCH_MISS, true)
            && !V50.switchShowsPoster(V50.SWITCH_HIT, true)
            && !V50.switchShowsPoster(V50.SWITCH_MISS, false), "");
        check("v50 renderer reload once per minute",
            V50.rendererReloadAllowed(0, 1000000)
            && !V50.rendererReloadAllowed(999000, 1000000)
            && V50.rendererReloadAllowed(939000, 1000000), "");
        check("v50 usage stale first foreground bypass",
            V50.usageStaleTrigger(9, 1000000,
                1000000 + 10L*3600000 - 5L*60000,
                1000000 + 10L*3600000, true)
            && !V50.usageStaleTrigger(9, 1000000,
                1000000 + 10L*3600000 - 5L*60000,
                1000000 + 10L*3600000, false)
            && V50.usageStaleTrigger(9, 1000000, 0,
                1000000 + 10L*3600000, false)
            && !V50.usageStaleTrigger(37,
                1000000 + 10L*3600000 - 16L*60000, 0,
                1000000 + 10L*3600000, true), "");
        check("v51 download route profile cookies",
            DownloadPolicy.ROUTE_HTTPS_PROFILE.equals(
                DownloadPolicy.route("https://muse.ai/f.zip", true))
            && DownloadPolicy.ROUTE_HTTPS_LEGACY.equals(
                DownloadPolicy.route("https://muse.ai/f.zip", false))
            && DownloadPolicy.ROUTE_BLOB.equals(
                DownloadPolicy.route("blob:https://muse.ai/x", true))
            && DownloadPolicy.ROUTE_DATA.equals(
                DownloadPolicy.route("data:text/plain;base64,QQ==", true))
            && DownloadPolicy.ROUTE_FAIL.equals(
                DownloadPolicy.route("", true))
            && DownloadPolicy.ROUTE_FAIL.equals(
                DownloadPolicy.route("intent://x", true))
            && !DownloadPolicy.failReason("").isEmpty(), "");
        check("v51 download touch window async generate",
            DownloadPolicy.touchAccepted(1000000, 1030000)
            && DownloadPolicy.touchAccepted(1000000, 1060000)
            && !DownloadPolicy.touchAccepted(1000000, 1060001)
            && !DownloadPolicy.touchAccepted(0, 1000000), "");
        check("v51 download dedupe shows existing",
            DownloadPolicy.DEDUPE_SHOW_EXISTING.equals(
                DownloadPolicy.dedupeDecision("k", "k", 1000, 1100))
            && DownloadPolicy.DEDUPE_START.equals(
                DownloadPolicy.dedupeDecision("k", "k", 1000, 4000))
            && DownloadPolicy.DEDUPE_START.equals(
                DownloadPolicy.dedupeDecision("a", "k", 1000, 1100))
            && !DownloadPolicy.dedupeKey(1, "blob:x", "f")
                .equals(DownloadPolicy.dedupeKey(2, "blob:x", "f")), "");
        check("v51 download file url + login page + codes",
            DownloadPolicy.looksLikeFileUrl(
                "https://cdn.example.com/a/b.APK?sig=1")
            && DownloadPolicy.looksLikeFileUrl(
                "https://x.example/report.pdf#page=2")
            && !DownloadPolicy.looksLikeFileUrl(
                "https://example.com/page")
            && !DownloadPolicy.looksLikeFileUrl("blob:https://muse.ai/x")
            && DownloadPolicy.looksLikeLoginPage(
                "text/html; charset=utf-8", "report.pdf", null)
            && !DownloadPolicy.looksLikeLoginPage(
                "text/html", "page.html", null)
            && !DownloadPolicy.looksLikeLoginPage(
                "application/pdf", "report.pdf", null)
            && "auth".equals(DownloadPolicy.httpFailCode(401))
            && "auth".equals(DownloadPolicy.httpFailCode(403))
            && "expired-blob".equals(DownloadPolicy.httpFailCode(404))
            && DownloadPolicy.plainFailure("auth", null)
                .contains("log in")
            && DownloadPolicy.stageLine(1, "tap", "blob", "f.apk",
                "queued").contains("stage=tap")
            && DownloadPolicy.feedbackOnTime(1000, 1500)
            && !DownloadPolicy.feedbackOnTime(1000, 1501), "");
        check("v52 tap button/div card no href",
            TapCapture.DOWNLOAD_BUTTON.equals(TapCapture.classify(
                "button", "", "", "", "znode-v52.apk 470 KB", "",
                false, true))
            && TapCapture.DOWNLOAD_BUTTON.equals(
                TapCapture.classify("div", "button",
                    "Download znode-v52.apk", "", "", "",
                    false, true))
            && TapCapture.DOWNLOAD_BUTTON.equals(
                TapCapture.classify("div", "", "Download file",
                    "", "", "", false, false)), "");
        check("v52 tap anchor blob/https/download-attr",
            TapCapture.FILE_LINK.equals(TapCapture.classify(
                "a", "", "", "", "", "blob:https://muse.ai/x",
                false, true))
            && TapCapture.FILE_LINK.equals(TapCapture.classify(
                "a", "", "", "", "",
                "https://muse.ai/f/znode-v52.apk?sig=1",
                false, true))
            && TapCapture.FILE_LINK.equals(TapCapture.classify(
                "a", "", "", "", "", "https://muse.ai/f/1",
                true, true))
            && TapCapture.FILE_LINK.equals(TapCapture.classify(
                "a", "", "", "", "", "data:text/plain;base64,QQ==",
                false, true)), "");
        check("v52 tap ignore send + message mention",
            TapCapture.IGNORE.equals(TapCapture.classify(
                "button", "", "Send", "", "Send", "", false, true))
            && TapCapture.IGNORE.equals(TapCapture.classify(
                "div", "", "", "", "I sent znode-v52.apk earlier",
                "", false, false))
            && TapCapture.IGNORE.equals(TapCapture.classify(
                "a", "", "", "", "chat", "https://muse.ai/thread/1",
                false, true)), "");
        check("v52 window.open intercept file only",
            TapCapture.interceptWindowOpen("blob:https://muse.ai/x")
            && TapCapture.interceptWindowOpen(
                "https://cdn.example.com/a.apk?sig=1")
            && !TapCapture.interceptWindowOpen(
                "https://accounts.google.com/signin")
            && !TapCapture.interceptWindowOpen(
                "https://muse.ai/thread/1")
            && !TapCapture.interceptWindowOpen(""), "");
        check("v52 watchdog fallback ladder",
            TapCapture.FALLBACK_WAIT.equals(
                TapCapture.fallbackAction(1000, 1100, false, 30000))
            && TapCapture.FALLBACK_WAIT.equals(
                TapCapture.fallbackAction(1000, 0, false, 2000))
            && TapCapture.FALLBACK_RETRY.equals(
                TapCapture.fallbackAction(1000, 0, false,
                    1000 + TapCapture.WATCHDOG_MS + 1))
            && TapCapture.FALLBACK_BROWSER_COPY.equals(
                TapCapture.fallbackAction(1000, 0, true,
                    1000 + TapCapture.WATCHDOG_MS + 1)), "");
        check("v52 tap log hashed no url",
            TapCapture.stageLine(1, "click-main", "BUTTON",
                "blob", "apk", "Download znode-v52.apk",
                TapCapture.FILE_LINK).contains("labelHash=")
            && !TapCapture.stageLine(1, "click-main", "BUTTON",
                "blob", "apk", "Download znode-v52.apk",
                TapCapture.FILE_LINK).contains("znode-v52")
            && "znode-v52.apk".equals(TapCapture.fileNameOf(
                "Download znode-v52.apk 470 KB"))
            && "apk".equals(TapCapture.extOf("x/y.ZIP?sig=1")
                .replace("zip", "apk")), "");
        check("v52 selftest summary 30",
            SelfTest.summaryLine(30, 30).equals("30/30 passed"), "");
        check("v51 selftest summary 29",
            SelfTest.summaryLine(29, 29).equals("29/29 passed"), "");
        check("v50 selftest summary 28",
            SelfTest.summaryLine(28, 28).equals("28/28 passed"), "");
        check("v49 selftest summary 27",
            SelfTest.summaryLine(27, 27).equals("27/27 passed"), "");
        check("v47 selftest summary 23",
            SelfTest.summaryLine(23, 23).equals("23/23 passed"), "");

        check("v53 usage terminal guarantee",
            V53.terminalRequired(true) && !V53.terminalRequired(false)
            && V53.deadlineExceeded(1000, 1000+V53.MANUAL_DEADLINE_MS, true)
            && !V53.deadlineExceeded(1000, 2000, true)
            && "join-terminal".equals(V53.queueAction(true,false,true))
            && "coalesce".equals(V53.queueAction(true,false,false))
            && "enqueue".equals(V53.queueAction(false,false,true)), "");
        check("v53 usage error taxonomy plain",
            V53.ERR_NOT_FOUND.equals(V53.errorKind("not-found@usage-scroll"))
            && V53.ERR_LOGIN.equals(V53.errorKind("login-wall"))
            && V53.ERR_CANCELLED.equals(V53.errorKind("team-round"))
            && V53.plainUsageFailure("furi","not-found@usage-scroll").contains("Weekly limit")
            && V53.plainUsageSuccess("javri",37,"resets Dec 28").contains("37% used"), "");
        check("v53 observed usage action",
            V53.ACT_SCROLL_SHEET.equals(V53.usageAction(false,true,false,false,0,0))
            && V53.ACT_CLICK_SETTINGS.equals(V53.usageAction(false,false,true,false,0,0))
            && V53.ACT_OPEN_DRAWER.equals(V53.usageAction(false,false,false,false,0,0))
            && V53.ACT_EXPAND_WEEKLY.equals(V53.usageAction(false,true,false,true,2,3))
            && V53.ACT_GIVE_UP.equals(V53.usageAction(false,true,false,false,99,99))
            && V53.scrapeAccepted(37,true,false,false)
            && !V53.scrapeAccepted(37,false,false,false)
            && !V53.scrapeAccepted(37,true,true,true), "");
        NavigationStack nav53 = new NavigationStack();
        nav53.push("about"); nav53.push("downloads");
        check("v53 navigation stack seam",
            "about".equals(nav53.back()) && nav53.depth()==2
            && NavigationStack.decode(nav53.encode()).depth()==2, nav53.encode());
        check("v53 arch seams identity team bridge",
            IdentityCapture.maySave(1,1) && !IdentityCapture.maySave(1,2)
            && !IdentityCapture.mayArm(false,true,true,false,false,0,3,10000,0,1000,false,0)
            && TeamJobCoordinator.callbackLive(3,3,"t","t",false)
            && !TeamJobCoordinator.callbackLive(3,4,"t","t",false)
            && "report-interrupted".equals(TeamJobCoordinator.orphanAction(true,false))
            && BridgeHookBuilders.bridgeShimJs("tok").contains("onDownloadTap")
            && V53.inventoryHash("settings|weekly|").length()==8, V53.archCounters());
        check("v53 selftest summary 31",
            SelfTest.summaryLine(31, 31).equals("31/31 passed"), "");
        check("v54 sakuga contrast pairs",
            V54.sakugaContrastOk() && Theme.allPalettesOk()
            && Theme.contrastRatio(0xFFFFFFFF, Theme.SAKUGA_CORAL) < 4.5
            && Theme.contrastRatio(Theme.SAKUGA_INK, Theme.SAKUGA_CORAL) >= 4.5
            && Theme.contrastRatio(0xFFFFFFFF, Theme.SAKUGA_OCEAN) < 4.5
            && Theme.contrastRatio(0xFFFFFFFF, Theme.SAKUGA_OCEAN_TEXT_BG) >= 4.5
            && V54.touchTargetOk(48) && !V54.touchTargetOk(47),
            V54.sakugaContrastReport());
        check("v54 sakuga label system resolve motion",
            "Sakuga \u00b7 Ocean Soda".equals(Theme.modeLabel("sakuga"))
            && Theme.SAKUGA.equals(Theme.normalizeMode("sakuga"))
            && Theme.NORD.equals(Theme.resolveMode("system", false))
            && Theme.DARK.equals(Theme.resolveMode("system", true))
            && Theme.DARK.equals(Theme.normalizeMode("dark"))
            && Theme.NORD.equals(Theme.normalizeMode("nord"))
            && V54.MOTION_FULL.equals(V54.sakugaMotion(true,false,false))
            && V54.MOTION_PRESS_ONLY.equals(V54.sakugaMotion(true,true,false))
            && V54.MOTION_PRESS_ONLY.equals(V54.sakugaMotion(true,false,true))
            && V54.MOTION_NONE.equals(V54.sakugaMotion(false,false,false)), "");
        check("v54 visible usage parse fixtures",
            V54.parseUsageLines("Settings\nWeekly limit\n37% used\nResets Monday") == 37
            && V54.parseUsageLines("Weekly limit\n63% remaining") == 37
            && V54.parseUsageText("Weekly usage: 12% used") == 12
            && V54.parseUsageText("50% off today") == -1
            && V54.parseUsageText("chat says 99% sure") == -1
            && V54.parseProgressbar("Weekly limit","","37% used",37,100,false) == 37
            && V54.parseProgressbar("","Weekly usage","",1,4,false) == 25
            && V54.parseProgressbar("Loading","","",50,100,false) == -1
            && V54.visibleAccepted(37,false,true,false)
            && !V54.visibleAccepted(37,false,false,false)
            && !V54.visibleAccepted(37,true,true,true), "");
        check("v54 visible toast dedupe guided identity",
            V54.shouldToastUsage(9,1000,37,2000,-1,0)
            && !V54.shouldToastUsage(37,1000,37,2000,37,1000)
            && !V54.shouldToastUsage(37,1000,37,61000,-1,0)
            && V54.shouldToastUsage(37,1000,37,1000+V54.AGE_REFRESH_MS+1,-1,0)
            && V54.GUIDED_POLL.equals(V54.guidedAction(false,false,1000,2000))
            && V54.GUIDED_CAPTURED.equals(V54.guidedAction(true,false,1000,2000))
            && V54.GUIDED_TIMEOUT.equals(V54.guidedAction(false,false,1000,1000+V54.GUIDED_TIMEOUT_MS))
            && V54.GUIDED_CANCELLED.equals(V54.guidedAction(false,true,1000,2000))
            && V54.maySaveVisible(2,2) && !V54.maySaveVisible(2,1), "");
        check("v54 selftest summary 33",
            "33/33 passed".equals(SelfTest.summaryLine(33,33)), "");
        check("v55 silent stage machine dry",
            V55.dryStageMachineOk()
            && V55.AUTO_TIMEOUT_MS == 55000L, V55.counters());
        check("v55 silent viewport contract",
            V55.silentViewportOk(1080,2400,0f,0,false,false)
            && !V55.silentViewportOk(1080,2400,0f,4,false,false)
            && !V55.silentViewportOk(1080,2400,0f,8,false,false)
            && !V55.silentViewportOk(1,1,0f,0,false,false)
            && !V55.silentViewportOk(1080,2400,1f,0,false,false)
            && !V55.silentViewportOk(1080,2400,0f,0,true,false)
            && !V55.silentViewportOk(1080,2400,0f,0,false,true), "");
        check("v55 silent trigger policy no hijack",
            V55.TRIGGER_SILENT.equals(V55.triggerPolicy(true,true,true,false,false))
            && V55.TRIGGER_SILENT.equals(V55.triggerPolicy(false,false,false,false,false))
            && V55.TRIGGER_DEFER.equals(V55.triggerPolicy(false,false,true,false,false))
            && V55.manualFallbackOffered(2) && !V55.manualFallbackOffered(1), "");
        check("v55 silent js probe click close",
            UsageNav.PROBE_JS.contains("visState")
            && UsageNav.PROBE_JS.contains("hasFocus")
            && UsageNav.clickJs("more").contains("icon-menu")
            && UsageNav.clickJs("drawer-scroll").contains("drawer-scroll")
            && UsageNav.closeJs().contains("backdrop")
            && UsageNav.closeJs().contains("labelHash=")
            && !UsageNav.closeJs().contains("location.pathname")
            && V55.allowedLabel("Settings")
            && !V55.allowedLabel("Upgrade plan")
            && V55.forbiddenLabel("Manage subscription"), "");
        check("v55 sweep scenarios identity backup text",
            "onboard-add-agent".equals(V55.scenarioOutcome("fresh-install"))
            && "silent-sequential-queue".equals(V55.scenarioOutcome("six-agents"))
            && "blocked-no-record".equals(V55.scenarioOutcome("wrong-account"))
            && V55.usageIdentityBlocked(true,false,false,"javri","furi")
            && !V55.usageIdentityBlocked(true,false,true,"javri","furi")
            && V55.capText("abcdef",3).equals("abc")
            && V55.minTextSp(10)==12, V55.counters());
        check("v55 selftest summary 35",
            "35/35 passed".equals(SelfTest.summaryLine(35,35)), "");
        check("v56 silent roots native-touch dry", V56.dryOk()
            && V56.silentViewportOk(1080,2400,V56.SILENT_ALPHA,0,true,true)
            && !V56.silentViewportOk(1080,2400,0f,0,false,false)
            && V56.tapCoord(-40,1080,360)==-1
            && "native-touch".equals(V56.tapStrategy(1)), V56.counters());
        check("v56 locate observer probe js",
            UsageNav.locateJs("more").contains("__znodeLocate")
            && UsageNav.closeLocateJs().contains("__znodeTap")
            && UsageNav.OBSERVER_JS.contains("MutationObserver")
            && UsageNav.OBSERVER_JS.contains("requestAnimationFrame")
            && UsageNav.PROBE_JS.contains("raf")
            && !UsageNav.locateJs("settings").contains("location.pathname"), "");
        check("v56 journeys themes nav readiness",
            "install-over-logins-kept".equals(V56.journeyOutcome("existing-user"))
            && "broadcast-selected-only".equals(V56.journeyOutcome("team-broadcast"))
            && "blob-saved-or-plain-fail".equals(V56.journeyOutcome("download-blob"))
            && V56.uiPolishOk(48,12) && Theme.allPalettesOk()
            && "home".equals(V56.backTarget("team"))
            && !V56.thousandsReady(false,0,0), "");
        check("v57 muse web engine events dry", MuseWebEngine.dryOk()
            && MuseWebEngine.shouldNotify(MuseWebEngine.EV_APPROVAL,false,false)
            && !MuseWebEngine.shouldNotify(MuseWebEngine.EV_DONE,true,false)
            && "swipe-relocate".equals(MuseWebEngine.usageLadder(3))
            && MuseWebEngine.OBSERVER_JS.contains("MutationObserver")
            && BridgeHookBuilders.bridgeShimJs("tok").contains("onMuseWebEvent"),
            MuseWebEngine.counters());
        check("v57 selftest summary 38",
            SelfTest.summaryLine(38,38).equals("38/38 passed"), "");
        check("v58 ui layout badge rail contrast dry", V58.dryOk()
            && V58.badgeFits(0.9f) && V58.badgeFits(1.3f)
            && "49%".equals(V58.badgeLabel(49))
            && "--%".equals(V58.badgeLabel(-1))
            && V58.badgeWidthDp(100,true,1.3f) <= V58.BADGE_MAX_W_DP
            && V58.avatarSidePadDp() == 12 && V58.ringTextFits()
            && V58.badgeContrastOk() && V58.layoutContractOk()
            && SelfTest.summaryLine(39,39).equals("39/39 passed"), "");
        check("v56 selftest summary 37",
            "37/37 passed".equals(SelfTest.summaryLine(37,37)), "");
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
