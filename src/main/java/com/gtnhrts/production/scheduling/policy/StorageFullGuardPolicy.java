package com.gtnhrts.production.scheduling.policy;

/** 背包与仓储满槽位合并余量与双满死锁判定策略（纯 Java 零副作用）。 */
public final class StorageFullGuardPolicy {
    private StorageFullGuardPolicy() {}

    public static int terminalDepositSlots(int free, int matchingCount, int limit, int requested) {
        if (requested <= 0) return 0;
        if (free != 0) return Math.max(1, free);
        return computePartialStackMergeRoom(matchingCount, limit) >= requested ? 1 : 0;
    }

    public static boolean tryNextDepositChest(boolean noFittingSlot, int attemptsWithoutTransfer) {
        return noFittingSlot || attemptsWithoutTransfer > 0;
    }

    public static int depositTarget(int freeSlots, int evictableSlots, int requiredFreeSlots) {
        return Math.min(freeSlots + evictableSlots, requiredFreeSlots + 2);
    }

    public static int computePartialStackMergeRoom(int chestTotalCount, int maxStackSize) {
        if (chestTotalCount <= 0 || maxStackSize <= 1) {
            return 0;
        }
        int partialRem = chestTotalCount % maxStackSize;
        return partialRem > 0 ? (maxStackSize - partialRem) : 0;
    }

    public static boolean shouldAbortForFullInventoryAndStorage(boolean depositActionAvailable,
                                                                boolean fetchActionAvailable,
                                                                boolean readyToLaunchWithCarriedInputs,
                                                                int freeInvSlots) {
        if (depositActionAvailable || fetchActionAvailable || readyToLaunchWithCarriedInputs) {
            return false;
        }
        return freeInvSlots <= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
    }
}
