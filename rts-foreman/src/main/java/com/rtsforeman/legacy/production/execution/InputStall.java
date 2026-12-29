package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 只收集当前方案中已满足机器条件、却缺少消耗品的工序。 */
final class InputStall {
    record Source(ItemKey material, BlockPos3 storage) {}

    private boolean missingInputs;
    private final Set<Source> exhausted = new HashSet<>();

    void recordStage(Collection<ItemKey> missing, boolean missingTool,
                     Map<ItemKey, Set<BlockPos3>> exhaustedStorages) {
        if (missing.isEmpty()) return;
        missingInputs = true;
        // 同时缺模具时，只有真的完成过工序才重算。单纯找不到工具不能反复触发补做。
        if (missingTool) return;

        for (ItemKey material : missing) {
            for (var entry : exhaustedStorages.entrySet()) {
                if (!entry.getKey().matches(material)) continue;
                for (BlockPos3 pos : entry.getValue()) exhausted.add(new Source(entry.getKey(), pos));
            }
        }
    }

    boolean shouldReplan(boolean madeProgress, int retries, Set<Source> reviewed) {
        // 同一次诊断中所有已核实的缺口一起记下，避免一只箱子触发多次重算。
        boolean newEvidence = reviewed.addAll(exhausted);
        return TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(
                missingInputs, madeProgress, retries, newEvidence);
    }
}
