package com.shafayat.javrimulti;

/**
 * v47 profile-first agent screen: ONE activity in the main task /
 * main process for migrated agents (AndroidX WebKit MULTI_PROFILE).
 * Normal use = one Recents card. All machinery (file upload,
 * downloads blob/https, avatar/identity capture, usage scrape,
 * session restore, menus) is inherited from BaseSlotActivity with
 * profileMode() safety: fail-closed profile gate, profile cookies
 * for downloads, per-agent restore URL, finish-only close/reset.
 * Unmigrated agents keep the legacy SlotN process path.
 *
 * v49 warm switch: the slot is mutable state of THIS activity.
 * Tapping J1/F2 swaps the visible warm WebView in place (cap
 * 2-3, other migrated agent preloaded idle) instead of finishing
 * the activity and reloading Muse (~3s loading screen per tap).
 * A live WebView is still never retargeted to another profile:
 * each slot keeps its own WebView with its own profile.
 */
public class AgentActivity extends BaseSlotActivity {
    private int currentSlot = -1;

    @Override protected int slotNumber() {
        if (currentSlot < 1) {
            int s = getIntent() == null ? 1
                : getIntent().getIntExtra("slot", 1);
            currentSlot = s < 1 || s > SlotStore.SLOT_COUNT ? 1 : s;
        }
        return currentSlot;
    }

    /** In-place warm switch (BaseSlotActivity.switchWarm). */
    @Override protected void setCurrentSlot(int slot) {
        if (slot >= 1 && slot <= SlotStore.SLOT_COUNT)
            currentSlot = slot;
    }

    @Override protected boolean profileMode() { return true; }
}
