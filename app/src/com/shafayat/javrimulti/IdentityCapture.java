package com.shafayat.javrimulti;

/** v53 architecture seam: identity-capture policy extracted from
 *  BaseSlotActivity's grab/save paths. Pure decisions: when a
 *  capture may arm, and whether a late callback may save (slot
 *  captured at arm time must still be the visible slot — a warm
 *  switch must never write J1 identity into F2). */
public final class IdentityCapture {
    private IdentityCapture() { }

    public static boolean mayArm(boolean destroyed, boolean museUrl,
            boolean teamActive, boolean probeActive,
            boolean usageNavActive, int attempts, int maxAttempts,
            long now, long lastAttemptAt, long minIntervalMs,
            boolean complete, long lastCompleteAt) {
        V53.countIdentity();
        if (destroyed || !museUrl) return false;
        if (teamActive || probeActive || usageNavActive) return false;
        if (attempts >= maxAttempts) return false;
        if (now - lastAttemptAt < minIntervalMs) return false;
        if (complete && now - lastCompleteAt < 10L * 60 * 1000)
            return false;
        if (complete) return false;
        return true;
    }

    public static boolean maySave(int capturedSlot, int currentSlot) {
        V53.countIdentity();
        return capturedSlot == currentSlot && capturedSlot > 0;
    }
}
