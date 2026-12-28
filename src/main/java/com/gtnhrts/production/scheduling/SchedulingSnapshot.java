package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 喂给 {@link IJobScheduler} 的纯只读订单状态快照（零 Minecraft 实体 / 容器 / 世界引用）。
 *
 * <p>使调度算法（无论是默认启发式评分器还是未来的滚动时域约束求解器）都成为完全确定性、无副作用的纯函数，
 * 既可在主循环每 tick 实时构建，也可直接由 {@code ProductionRecorder} 录制的离线状态回放驱动测试。
 */
public record SchedulingSnapshot(
        ProductionPlan plan,
        long jobTick,
        BlockPos3 playerFeet,
        int freeBagSlots,
        int runningMachineCount,
        int maxConcurrentMachines,
        boolean pauseNewDispatches,
        boolean cellBootstrapPending,
        int emptyUniversalCells,
        int cellTarget,
        BlockPos3 openCraftingStationPos,
        int stickyFetchStageIndex,
        int readySmelteryTopUpStageIndex,
        BlockPos3 readySmelteryTopUpPos,
        boolean allowPrepareAhead,
        Map<ItemKey, Integer> playerStock,
        Map<ItemKey, Integer> totalAvailableStock,
        Map<BlockPos3, Map<ItemKey, Integer>> storageSnapshots,
        List<RunningMachineView> runningMachines,
        List<PendingStageView> pendingStages,
        BlockPos3 depositChestPos,
        int depositableBagSlots
) {
    /** 兼容旧版 20 参构造（无主动卸货预览箱信息时默认不开启规划期主动卸货）。 */
    public SchedulingSnapshot(
            ProductionPlan plan,
            long jobTick,
            BlockPos3 playerFeet,
            int freeBagSlots,
            int runningMachineCount,
            int maxConcurrentMachines,
            boolean pauseNewDispatches,
            boolean cellBootstrapPending,
            int emptyUniversalCells,
            int cellTarget,
            BlockPos3 openCraftingStationPos,
            int stickyFetchStageIndex,
            int readySmelteryTopUpStageIndex,
            BlockPos3 readySmelteryTopUpPos,
            boolean allowPrepareAhead,
            Map<ItemKey, Integer> playerStock,
            Map<ItemKey, Integer> totalAvailableStock,
            Map<BlockPos3, Map<ItemKey, Integer>> storageSnapshots,
            List<RunningMachineView> runningMachines,
            List<PendingStageView> pendingStages) {
        this(plan, jobTick, playerFeet, freeBagSlots, runningMachineCount, maxConcurrentMachines,
                pauseNewDispatches, cellBootstrapPending, emptyUniversalCells, cellTarget,
                openCraftingStationPos, stickyFetchStageIndex, readySmelteryTopUpStageIndex,
                readySmelteryTopUpPos, allowPrepareAhead, playerStock, totalAvailableStock,
                storageSnapshots, runningMachines, pendingStages, null, 0);
    }
    /** 运行中机器的只读调度视图（含输出满 64 堵死预腾空时刻、重探退让标志与本波预计完工时刻）。 */
    public record RunningMachineView(
            int stageIndex,
            ProductionPlan.PlannedStage stage,
            WorldStation station,
            BlockPos3 collectPos,
            boolean workingInWorld,
            boolean complete,
            boolean readyForVisit,
            boolean readyToCollectNow,
            boolean prioritizeOutputRelease,
            boolean willSaturateOutputSlot,
            boolean retryingProbe,
            boolean furnaceWaveDue,
            int activeControllers,
            long nextCheckTick,
            long estimatedFinishTick,
            long refillBranchTicks,
            boolean stoppedRefill,
            boolean needsTopUp,
            int collectedOutput,
            double collectPriorityScore
    ) {
        public double distanceFrom(BlockPos3 from) {
            if (collectPos == null || from == null) return 0.0D;
            if (WorldStation.isZeroWalkVirtualStorage(collectPos) || WorldStation.isZeroWalkVirtualStorage(from)) {
                return 0.0D;
            }
            return Math.sqrt(collectPos.distSq(from));
        }
    }

    /** 尚未启动工序的只读调度视图（同时涵盖前置已完成的可启动工序与前置正在运行的可提前备料工序）。 */
    public record PendingStageView(
            int stageIndex,
            ProductionPlan.PlannedStage stage,
            boolean dependenciesComplete,
            boolean dependenciesRunningOrComplete,
            WorldStation freeStation,
            int parallelCount,
            boolean inputsInBag,
            boolean canStreamWaveFromBag,
            boolean inputsPhysicallyAvailable,
            boolean blockedByPowerOrTool,
            String blockReason,
            Map<ItemKey, Integer> missingDeficits,
            long estimatedDurationTicks,
            long criticalPathTicks,
            long machineTicks,
            int bucketOrder,
            int bucketSlotGrowth,
            boolean essential,
            int dependencyLayer,
            double candidateCost,
            boolean openCraftingGridCandidate
    ) {
        public PendingStageView {
            Objects.requireNonNull(stage, "stage");
            blockReason = blockReason == null ? "" : blockReason;
            missingDeficits = missingDeficits == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(missingDeficits));
        }

        public boolean isBootstrap(ProductionPlan plan) {
            return plan != null && plan.fluidCellBootstrapStageIndex >= 0
                    && stageIndex <= plan.fluidCellBootstrapStageIndex;
        }

        public boolean canLoadNow() {
            return inputsInBag || canStreamWaveFromBag;
        }

        public long readyBranchTicks() {
            return canLoadNow() ? criticalPathTicks : 0L;
        }
    }

    public SchedulingSnapshot {
        Objects.requireNonNull(plan, "plan");
        playerStock = copyMap(playerStock);
        totalAvailableStock = copyMap(totalAvailableStock);
        if (storageSnapshots == null || storageSnapshots.isEmpty()) {
            storageSnapshots = Map.of();
        } else {
            Map<BlockPos3, Map<ItemKey, Integer>> outer = new LinkedHashMap<>(storageSnapshots.size());
            storageSnapshots.forEach((pos, map) -> {
                if (pos != null && map != null && !map.isEmpty()) {
                    outer.put(pos, copyMap(map));
                }
            });
            storageSnapshots = Collections.unmodifiableMap(outer);
        }
        runningMachines = runningMachines == null ? List.of() : List.copyOf(runningMachines);
        pendingStages = pendingStages == null ? List.of() : List.copyOf(pendingStages);
        depositableBagSlots = Math.max(0, depositableBagSlots);
    }

    private static Map<ItemKey, Integer> copyMap(Map<ItemKey, Integer> src) {
        return src == null || src.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(src));
    }

    /** 汇总所有尚未完成工序预计产出的中间产物键集合（闲时提前备料绝不能去箱子里误找尚未烧出的半成品）。 */
    public Set<ItemKey> inFlightOrFutureStageOutputs(Set<Integer> completedStageIndices) {
        java.util.Set<ItemKey> outputs = new java.util.LinkedHashSet<>();
        for (ProductionPlan.PlannedStage s : plan.stages) {
            if (completedStageIndices != null && completedStageIndices.contains(s.stageIndex)) continue;
            if (s.recipe.primaryOutput != null) outputs.add(s.recipe.primaryOutput);
            for (var extra : s.actualExtraOutputs()) {
                if (extra != null && extra.item != null) outputs.add(extra.item);
            }
        }
        return Collections.unmodifiableSet(outputs);
    }
}
