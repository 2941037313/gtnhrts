package com.gtnhrts.production.scheduling.policy;

/** 路程感知派工 ROI 策略：对比原地等候与异步离开、以及邻近就绪机器顺路抢占收取（纯 Java 零副作用）。 */
public final class TravelAwareDispatchPolicy {
    public static final int INLINE_STAY_MAX_TICKS = 65;
    public static final int SOLO_INLINE_MAX_TICKS = 80;
    public static final double ADJACENT_COLLECT_RADIUS = 5.5D;
    public static final double CHAIN_COLLECT_RADIUS = 10.0D;
    public static final double SPRINT_BLOCKS_PER_TICK = 0.28D;
    public static final int GUI_REOPEN_OVERHEAD_TICKS = 16;

    private TravelAwareDispatchPolicy() {}

    public static int estimateRoundTripWalkTicks(double oneWayBlocks) {
        if (!Double.isFinite(oneWayBlocks)) return Integer.MAX_VALUE;
        double walkEachWay = Math.max(0.0D, oneWayBlocks - 2.5D);
        int walkTicks = (int) Math.ceil((2.0D * walkEachWay) / SPRINT_BLOCKS_PER_TICK);
        return walkTicks + GUI_REOPEN_OVERHEAD_TICKS;
    }

    public static boolean shouldRunAsync(boolean isMultiblock,
                                         boolean producesHotUnprotected,
                                         boolean isChancedOutput,
                                         boolean exceedsSingleLoadCapacity,
                                         int estimatedDurationTicks,
                                         boolean hasOtherWork,
                                         double nearestOtherWorkDistBlocks) {
        if (isMultiblock || producesHotUnprotected || isChancedOutput || exceedsSingleLoadCapacity) {
            return true;
        }
        if (!hasOtherWork) {
            return estimatedDurationTicks > SOLO_INLINE_MAX_TICKS;
        }
        if (estimatedDurationTicks > INLINE_STAY_MAX_TICKS) {
            return true;
        }
        return estimatedDurationTicks > estimateRoundTripWalkTicks(nearestOtherWorkDistBlocks);
    }

    public static boolean shouldPreemptWithAdjacentCollect(double collectDistBlocks, boolean machineStillWorking) {
        return !machineStillWorking && collectDistBlocks <= ADJACENT_COLLECT_RADIUS;
    }

    public static boolean shouldChainReadyCollectBeforePending(boolean isReadyToCollectNow,
                                                               double collectDistBlocks,
                                                               double pendingStageDistBlocks) {
        if (!isReadyToCollectNow || !Double.isFinite(collectDistBlocks)) {
            return false;
        }
        if (collectDistBlocks <= CHAIN_COLLECT_RADIUS) {
            return true;
        }
        return Double.isFinite(pendingStageDistBlocks)
                && collectDistBlocks * 2.0D < pendingStageDistBlocks;
    }
}
