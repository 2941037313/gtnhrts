package com.gtnhrts.production.scheduling.policy;

/** 涉液运行态机器前往收货与排液资格判定策略（纯 Java 零副作用）。 */
public final class CollectEligibilityPolicy {
    private CollectEligibilityPolicy() {}

    /** A compatible tank can collect a wave while universal cells are still being made. */
    public static boolean canVisitWithCarriers(boolean needsTopUp, int remaining, int small, int large,
                                               boolean bootstrapPending, boolean force) {
        return large > 0 || canVisitForCollect(needsTopUp, false, true, remaining,
                small, 0, false, bootstrapPending, force);
    }

    public static boolean canVisitForCollect(boolean needsTopUp,
                                             boolean isBootstrapStage,
                                             boolean primaryOutputIsFluid,
                                             int remainingPrimaryFluidMb,
                                             int totalEmptyUfc,
                                             int totalEmptyStdCells,
                                             boolean isOutputThousandMultiple,
                                             boolean ufcBootstrapPending,
                                             boolean forceUnblockIdleDeadlock) {
        if (needsTopUp || isBootstrapStage || !primaryOutputIsFluid || forceUnblockIdleDeadlock) {
            return true;
        }
        long effectiveEmpty = Math.max(0L, totalEmptyUfc)
                + (isOutputThousandMultiple ? Math.max(0, totalEmptyStdCells) : 0);
        if (effectiveEmpty <= 0) {
            return false;
        }
        int cellsNeededToFinish = 1 + (Math.max(1, remainingPrimaryFluidMb) - 1) / 1000;
        if (effectiveEmpty >= cellsNeededToFinish) {
            return true;
        }
        return !ufcBootstrapPending;
    }
}
