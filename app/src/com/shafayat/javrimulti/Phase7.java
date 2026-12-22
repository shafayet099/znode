package com.shafayat.javrimulti;

/**
 * v45 Phase 7 release hardening: pure decision helpers extracted
 * from the existing v44 behaviour so tester-simulation fixtures
 * (fresh install, logged-out, offline, low RAM, delete-team
 * mid-round, process death, update from v44, migration honesty,
 * rollback, dev-diagnostics visibility) test the real code paths
 * on the JVM. No Android imports, no behaviour change intended:
 * every helper mirrors the branch it replaced, word for word
 * where a user-facing string is involved.
 */
public final class Phase7 {
    private Phase7() { }

    // ---------- fresh install vs existing user ----------
    // Mirrors Phase6.maybeOnboard: a fresh install (no named agent,
    // guide unseen) sees onboarding; an existing user updating
    // (named agents present) is auto-marked seen and never nagged;
    // once seen it stays hidden.
    public static String onboardingAction(boolean seen,
                                          boolean anyNamedAgent) {
        if (seen) return "hidden";
        if (anyNamedAgent) return "mark-seen-existing";
        return "show";
    }

    // ---------- developer diagnostics visibility ----------
    // Normal Settings stays clean: the whole Developer section
    // (probe, diagnostics log, self-test, signing fingerprint) is
    // GONE until developer mode is switched on (7 taps).
    public static boolean devDiagnosticsVisible(boolean devMode) {
        return devMode;
    }

    // ---------- low RAM ----------
    // Mirrors BaseSlotActivity.onTrimMemory. Level values are
    // ComponentCallbacks2 constants: TRIM_MEMORY_RUNNING_CRITICAL
    // = 15, TRIM_MEMORY_UI_HIDDEN = 20. Bit 1 = clear WebView
    // cache (disk cache only, logins kept), bit 2 = freeMemory.
    public static final int TRIM_RUNNING_CRITICAL = 15;
    public static final int TRIM_UI_HIDDEN = 20;

    public static int lowRamAction(int trimLevel) {
        int action = 0;
        if (trimLevel >= TRIM_RUNNING_CRITICAL) action |= 1;
        if (trimLevel >= TRIM_UI_HIDDEN) action |= 2;
        return action;
    }

    // ---------- delete team mid-round ----------
    // Mirrors TeamStore.deleteTeam: only when the pending job
    // belongs to the deleted team is its waiting slot cancelled
    // (cancel file written, request file dropped, pendingJob
    // removed by the caller). Deleting any other team, or a job
    // with no valid waiting slot, cancels nobody. Returns the
    // slot to cancel, or 0 for none.
    public static int deleteTeamCancelSlot(String deletedTeamId,
                                           String jobTeamId,
                                           int waitingSlot,
                                           int slotCount) {
        if (deletedTeamId == null || jobTeamId == null) return 0;
        if (!deletedTeamId.equals(jobTeamId)) return 0;
        if (waitingSlot < 1 || waitingSlot > slotCount) return 0;
        return waitingSlot;
    }

    /** True when deleting this team must also drop the pending
     *  job (same-team job, valid waiting slot or not). */
    public static boolean deleteTeamDropsJob(String deletedTeamId,
                                             String jobTeamId) {
        return deletedTeamId != null
            && deletedTeamId.equals(jobTeamId);
    }

    // ---------- process death mid-round ----------
    // Mirrors TeamPage.onResumeCheck: a headless job whose engine
    // is still running the same jobId is live; a headless job
    // with no live engine means the process died — report it,
    // clear it, never resend. Legacy (slot-screen) jobs keep
    // their result-file / timeout checks.
    public static String processDeathAction(String engine,
                                            boolean engineRunning,
                                            boolean sameJob) {
        if (!"headless".equals(engine)) return "legacy-check";
        if (engineRunning && sameJob) return "live";
        return "orphan-clear-no-resend";
    }

    // ---------- update from v44 / install verification ----------
    // Mirrors the order of refusals in
    // UpdateCheck.verifyDownloadedApk after the package check:
    // not-newer first, then signer, then release-note SHA-256.
    // shaState: 1 = matches, 0 = no hash to check, -1 = mismatch.
    // Codes are the existing diagnostics codes, unchanged.
    public static String updateInstallDecision(long installedCode,
                                               long candidateCode,
                                               boolean sameSigner,
                                               int shaState) {
        if (candidateCode <= installedCode) return "not-newer";
        if (!sameSigner) return "signer-mismatch";
        if (shaState < 0) return "sha256-mismatch";
        return "verified";
    }

    // ---------- rollback honesty ----------
    // Android will not install an older versionCode over a newer
    // one. The only rollback route is uninstall + install the old
    // APK, which deletes slot/profile logins and local data — so
    // export a backup first and expect to sign in again. This is
    // stated plainly instead of promising a clean downgrade.
    public static String rollbackDecision(long installedCode,
                                          long candidateCode) {
        if (candidateCode > installedCode) return "install-over";
        if (candidateCode == installedCode)
            return "same-version-no-install";
        return "downgrade-needs-uninstall-loses-logins";
    }

    public static String rollbackNote() {
        return "Updates install over the current app — never "
            + "uninstall first, or slot logins and teams are lost. "
            + "Going back to an older version is not an "
            + "install-over: Android blocks downgrades, so "
            + "rollback means export a backup (Settings → "
            + "Export backup), uninstall, install the old APK, "
            + "import the backup and sign in to each agent again.";
    }

    // ---------- offline ----------
    // The exact plain message UpdateCheck shows when a check
    // cannot reach the network. Nothing is queued or retried
    // silently; the user taps again when back online.
    public static String offlineMessage() {
        return "No connection. Check your internet and try again.";
    }

    // ---------- migration / re-login honesty ----------
    // Mirrors Phase6.healthLabel word for word. A legacy-only
    // agent is NOT claimed as migrated: team chat needs the
    // one-time profile sign-in, and the label says so. A known
    // identity mismatch is never hidden behind "ready".
    public static String migrationLabel(boolean named,
                                        boolean migrated,
                                        boolean mismatch) {
        if (!named) return "empty slot";
        if (mismatch) return "check identity";
        if (migrated) return "profile ready";
        return "legacy only — migrate for team engine";
    }
}
