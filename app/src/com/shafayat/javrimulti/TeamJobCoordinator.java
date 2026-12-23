package com.shafayat.javrimulti;

/** v53 architecture seam: team-job lifecycle policy extracted
 *  from TeamPage/HeadlessTeamEngine. Pure decisions: a result
 *  callback is live only for its exact job generation + team;
 *  orphaned pending jobs are reported, never resent; usage
 *  refresh yields to a running team round (lease). */
public final class TeamJobCoordinator {
    private TeamJobCoordinator() { }

    public static boolean callbackLive(long issuedGen, long currentGen,
            String issuedTeam, String currentTeam, boolean finished) {
        V53.countTeamJob();
        if (finished) return false;
        if (issuedGen != currentGen) return false;
        if (issuedTeam == null || currentTeam == null) return false;
        return issuedTeam.equals(currentTeam);
    }

    /** Process death mid-round: honest interruption, no resend. */
    public static String orphanAction(boolean pendingJobExists,
            boolean engineRunning) {
        V53.countTeamJob();
        if (!pendingJobExists) return "none";
        return engineRunning ? "wait" : "report-interrupted";
    }

    /** Team round outranks background usage refresh. */
    public static boolean usageMustYield(boolean teamRoundRunning) {
        V53.countTeamJob();
        return teamRoundRunning;
    }
}
