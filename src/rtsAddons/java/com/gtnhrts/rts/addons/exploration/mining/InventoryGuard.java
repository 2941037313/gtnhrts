package com.gtnhrts.rts.addons.exploration.mining;

import java.util.Objects;

/** Read-only inventory pressure guard; does not move items or choose containers. */
public final class InventoryGuard {
    public record Decision(boolean canBreak, boolean returnRequired, MiningStopReason reason) {
        public Decision {
            if (canBreak && reason != null) throw new IllegalArgumentException("canBreak has no stop reason");
            if (!canBreak && reason == null && !returnRequired) {
                throw new IllegalArgumentException("blocked decision needs reason");
            }
        }
    }

    private InventoryGuard() {
    }

    public static Decision evaluate(int freeSlots, int totalSlots, MiningPolicy policy, boolean taskFinished) {
        Objects.requireNonNull(policy, "policy");
        if (freeSlots < 0 || totalSlots < 0 || freeSlots > totalSlots) {
            throw new IllegalArgumentException("freeSlots must be within 0..totalSlots");
        }
        if (taskFinished) return new Decision(false, true, null);
        if (freeSlots <= policy.minFreeSlots()) {
            return new Decision(false, true, MiningStopReason.INVENTORY_FULL);
        }
        return new Decision(true, false, null);
    }

    public static boolean canBreak(int freeSlots, int totalSlots, MiningPolicy policy) {
        return evaluate(freeSlots, totalSlots, policy, false).canBreak();
    }

    /** Resulting free slots after an explicitly confirmed addition; never silently clamps inventory. */
    public static int afterAdd(int freeSlots, int totalSlots, int addedItems) {
        if (freeSlots < 0 || totalSlots < 0 || freeSlots > totalSlots || addedItems < 0) {
            throw new IllegalArgumentException("invalid inventory addition");
        }
        if (addedItems > freeSlots) throw new IllegalArgumentException("not enough free slots");
        return freeSlots - addedItems;
    }
}
