package com.gtnhrts.production.scheduling.policy;

/** 前置流体空单元预防性自举工序收尾结项策略（纯 Java 零副作用）。 */
public final class BootstrapCompletionPolicy {
    private BootstrapCompletionPolicy() {}

    public static boolean canCompleteJobDespiteAuxiliaryBootstrapFailure(int failedStageIdx,
                                                                         int fluidCellBootstrapStageIndex,
                                                                         boolean[] completedStages) {
        if (fluidCellBootstrapStageIndex < 0 || completedStages == null || completedStages.length == 0) {
            return false;
        }
        if (failedStageIdx < 0 || failedStageIdx > fluidCellBootstrapStageIndex) {
            return false;
        }
        if (fluidCellBootstrapStageIndex >= completedStages.length - 1) {
            return false;
        }
        for (int i = fluidCellBootstrapStageIndex + 1; i < completedStages.length; i++) {
            if (!completedStages[i]) {
                return false;
            }
        }
        return true;
    }
}
