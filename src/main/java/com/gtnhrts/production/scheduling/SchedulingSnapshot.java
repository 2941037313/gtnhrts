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
        int depositableBagSlots,
        Set<Integer> completedStageIndices,
        QueueContext queue,
        Map<ItemKey, BagSpace> bagSpace
) {
    /** Counts are in items, never in stacks. Merge space is measured against the actual stack and tags. */
    public record BagSpace(int stackLimit, int mergeSpace) {
        public BagSpace {
            stackLimit = Math.max(1, stackLimit);
            mergeSpace = Math.max(0, mergeSpace);
        }

        public int fit(int requested, int slots) {
            return (int) Math.min(Math.max(0, requested), (long) Math.max(0, slots) * stackLimit + mergeSpace);
        }

        public int slots(int items) {
            return items <= mergeSpace ? 0 : 1 + (items - mergeSpace - 1) / stackLimit;
        }
    }

    public PendingStageView pending(int index) {
        for (var view : pendingStages) if (view.stageIndex == index) return view;
        return null;
    }

    public BagSpace spaceFor(ItemKey key, int fallback) {
        return bagSpace.getOrDefault(key, new BagSpace(fallback, 0));
    }

    /** 全局机器数含其他订单。库存和候选由执行层按高优先级保留、实时机器状态和热防护筛选。 */
    public record QueueContext(Map<ItemKey, Integer> priority, Map<ItemKey, Integer> demand,
                               boolean hasOtherWork, int otherMachineCount, Set<ItemKey> incoming) {
        public static final QueueContext EMPTY = new QueueContext(Map.of(), Map.of(), false, 0, Set.of());

        public QueueContext {
            priority = copyMap(priority);
            demand = copyMap(demand);
            otherMachineCount = Math.max(0, otherMachineCount);
            incoming = Set.copyOf(incoming);
        }
    }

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
        List<PendingStageView> pendingStages,
        BlockPos3 depositChestPos,
        int depositableBagSlots,
        Set<Integer> completedStageIndices) {
        this(plan, jobTick, playerFeet, freeBagSlots, runningMachineCount, maxConcurrentMachines,
                pauseNewDispatches, cellBootstrapPending, emptyUniversalCells, cellTarget,
                openCraftingStationPos, stickyFetchStageIndex, readySmelteryTopUpStageIndex,
                readySmelteryTopUpPos, allowPrepareAhead, playerStock, totalAvailableStock,
                storageSnapshots, runningMachines, pendingStages, depositChestPos, depositableBagSlots,
                completedStageIndices, QueueContext.EMPTY, Map.of());
    }

    /** 兼容旧版 20 参构造（无主动卸货预览箱与显式已完成集时使用）。 */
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
                storageSnapshots, runningMachines, pendingStages, null, 0, null);
    }

    /** 兼容 22 参构造（未显式传入已完成工序集时退回按活跃/待执行补集推断）。 */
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
            List<PendingStageView> pendingStages,
            BlockPos3 depositChestPos,
            int depositableBagSlots) {
        this(plan, jobTick, playerFeet, freeBagSlots, runningMachineCount, maxConcurrentMachines,
                pauseNewDispatches, cellBootstrapPending, emptyUniversalCells, cellTarget,
                openCraftingStationPos, stickyFetchStageIndex, readySmelteryTopUpStageIndex,
                readySmelteryTopUpPos, allowPrepareAhead, playerStock, totalAvailableStock,
                storageSnapshots, runningMachines, pendingStages, depositChestPos, depositableBagSlots, null);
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
            boolean refillWaveDue,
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

        public PendingStageView withDeficits(Map<ItemKey, Integer> missing) {
            return new PendingStageView(stageIndex, stage, dependenciesComplete, dependenciesRunningOrComplete,
                    freeStation, parallelCount, inputsInBag, canStreamWaveFromBag, inputsPhysicallyAvailable,
                    blockedByPowerOrTool, blockReason, missing, estimatedDurationTicks, criticalPathTicks, machineTicks,
                    bucketOrder, bucketSlotGrowth, essential, dependencyLayer, candidateCost, openCraftingGridCandidate);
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
        Objects.requireNonNull(queue, "queue");
        bagSpace = Map.copyOf(bagSpace);
        runningMachineCount += queue.otherMachineCount();
        allowPrepareAhead &= !queue.hasOtherWork();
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
        completedStageIndices = completedStageIndices == null
                ? null
                : Collections.unmodifiableSet(new java.util.LinkedHashSet<>(completedStageIndices));
    }

    /**
     * 返回权威已完成工序索引集合：运行期直接取自 {@code ProductionJob.completedStages[]}，
     * 彻底杜绝因机器临时被占（NO_STATION）漏出 {@code pendingStages} 而被补集逻辑误判为“已完成”；
     * 仅在未显式传参的旧版单测快照中回退至补集推断。
     */
    public Set<Integer> resolveCompletedStages() {
        if (completedStageIndices != null) {
            return completedStageIndices;
        }
        java.util.Set<Integer> activeOrPending = new java.util.LinkedHashSet<>();
        for (RunningMachineView r : runningMachines) {
            activeOrPending.add(r.stageIndex());
        }
        for (PendingStageView p : pendingStages) {
            activeOrPending.add(p.stageIndex());
        }
        java.util.Set<Integer> inferred = new java.util.LinkedHashSet<>();
        for (ProductionPlan.PlannedStage s : plan.stages) {
            if (!activeOrPending.contains(s.stageIndex)) {
                inferred.add(s.stageIndex);
            }
        }
        return Collections.unmodifiableSet(inferred);
    }

    private static Map<ItemKey, Integer> copyMap(Map<ItemKey, Integer> src) {
        return src == null || src.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(src));
    }

    /** 汇总所有尚未完成工序预计产出的中间产物键集合（闲时提前备料绝不能去箱子里误找尚未烧出的半成品）。 */
    public Set<ItemKey> inFlightOrFutureStageOutputs(Set<Integer> completedStageIndices) {
        java.util.Set<ItemKey> outputs = new java.util.LinkedHashSet<>(queue.incoming());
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
