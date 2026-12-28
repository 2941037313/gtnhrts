package com.gtnhrts.production.scheduling.policy;

/** 单趟存储提取容量封顶与多波次流式投料策略（纯 Java 零副作用）。 */
public final class FetchCapacityPolicy {
    public static final int MIN_SPARE_INV_SLOTS_AFTER_FETCH = 2;
    public static final int MAX_SINGLE_WAVE_INPUT_SLOTS = 12;

    private FetchCapacityPolicy() {}

    public static int computeMaxFetchAmountForTrip(int requestedAmount,
                                                   int effectiveFreeInvSlots,
                                                   int containerMaxStackSize,
                                                   int perContainerAmount,
                                                   int mergeableExistingSpaceInInv,
                                                   int alreadyCarriedAmount,
                                                   int singleBatchMinAmount) {
        if (requestedAmount <= 0) {
            return 0;
        }
        int safeStack = Math.max(1, containerMaxStackSize);
        int safeUnit = Math.max(1, perContainerAmount);
        int safeMerge = Math.max(0, mergeableExistingSpaceInInv);
        int safeMinBatch = Math.max(1, singleBatchMinAmount);
        int usableEmptySlots = Math.max(0, effectiveFreeInvSlots - MIN_SPARE_INV_SLOTS_AFTER_FETCH);
        long maxItems = (long) usableEmptySlots * (long) safeStack + (long) safeMerge;
        if (maxItems <= 0L) {
            if (alreadyCarriedAmount >= safeMinBatch) {
                return 0;
            }
            if (effectiveFreeInvSlots <= 0) {
                return 0;
            }
            int emergencySlots = Math.max(1, effectiveFreeInvSlots - 1);
            maxItems = (long) emergencySlots * (long) safeStack;
        }
        long maxAmount = Math.min((long) Integer.MAX_VALUE, maxItems * (long) safeUnit);
        return (int) Math.min((long) requestedAmount, maxAmount);
    }

    public static int clampSingleWaveSlotEstimate(int rawEstimatedSlots, boolean streamableMachineOrCollect) {
        int safeRaw = Math.max(0, rawEstimatedSlots);
        if (!streamableMachineOrCollect) {
            return safeRaw;
        }
        return Math.min(MAX_SINGLE_WAVE_INPUT_SLOTS, safeRaw);
    }

    public static boolean canStreamPartialWaveToMachine(boolean isMachineRecipe,
                                                        boolean allToolsCarried,
                                                        boolean atLeastOneBatchCarried,
                                                        boolean allRemainingDeficitsSlotCapped) {
        return isMachineRecipe && allToolsCarried && atLeastOneBatchCarried && allRemainingDeficitsSlotCapped;
    }
}
