package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 调度规划器默认挂载的 5 组核心声明式硬约束（纯 Java、彼此正交、可独立增删与单测）：
 * <ol>
 *   <li>{@link #DEPENDENCY}：DAG 前置依赖约束；</li>
 *   <li>{@link #MACHINE_CAPACITY}：最大并发机器数与物理工作站独占约束；</li>
 *   <li>{@link #MACHINE_TIMING}：机器到点/满槽预掏空时间窗约束；</li>
 *   <li>{@link #INVENTORY_AND_STOCK}：原料齐备、箱内有货且严禁误取在途半成品约束；</li>
 *   <li>{@link #BAG_SLOT_BUDGET}：背包空槽安全底线约束（防止拼单或提前备料塞爆收货空位）。</li>
 * </ol>
 */
public final class StandardConstraints {
    /** 闲时提前备料后必须保留的最低安全收货空槽数。 */
    public static final int PREPARE_AHEAD_MIN_SPARE_SLOTS = 6;
    /** 常规取货后至少保留的空槽底线。 */
    public static final int REGULAR_FETCH_MIN_SPARE_SLOTS = 2;

    private StandardConstraints() {}

    /** 约束 1：启动机器或执行合成前，工序的所有前置依赖必须已完成，且自身未重复完成/运行。 */
    public static final SchedulingConstraint DEPENDENCY = new SchedulingConstraint() {
        @Override
        public String name() {
            return "DEPENDENCY";
        }

        @Override
        public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
            if (action instanceof PlannedAction.LoadMachine || action instanceof PlannedAction.CraftAtStation) {
                int idx = action.stageIndex();
                if (idx < 0 || idx >= snapshot.plan().stages.size()) return false;
                if (state.completedStages.contains(idx) || state.runningMachines.containsKey(idx)) return false;
                ProductionPlan.PlannedStage stage = snapshot.plan().stages.get(idx);
                for (int dep : stage.dependsOn) {
                    if (!state.completedStages.contains(dep)) return false;
                }
            }
            return true;
        }
    };

    /** 约束 2：并发开机总数不超过上限，且同一物理坐标机器不能同时承接两道运行中工序。 */
    public static final SchedulingConstraint MACHINE_CAPACITY = new SchedulingConstraint() {
        @Override
        public String name() {
            return "MACHINE_CAPACITY";
        }

        @Override
        public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
            if (action instanceof PlannedAction.LoadMachine load) {
                if (snapshot.pauseNewDispatches()) return false;
                if (state.runningMachineCount >= snapshot.maxConcurrentMachines()) return false;
                if (load.station() != null && state.isStationOccupied(load.station().pos)) return false;
            }
            if (action instanceof PlannedAction.CraftAtStation && snapshot.pauseNewDispatches()) {
                return false;
            }
            return true;
        }
    };

    /** 约束 3：仅允许对正在运行且已到达收货/预掏空时刻的机器执行 {@link PlannedAction.CollectMachine}。 */
    public static final SchedulingConstraint MACHINE_TIMING = new SchedulingConstraint() {
        @Override
        public String name() {
            return "MACHINE_TIMING";
        }

        @Override
        public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
            if (action instanceof PlannedAction.CollectMachine collect) {
                PlanningState.ActiveMachine run = state.runningMachines.get(collect.stageIndex());
                if (run == null) return false;
                if (state.currentTick == snapshot.jobTick()) {
                    for (var view : snapshot.runningMachines())
                        if (view.stageIndex() == collect.stageIndex()) return view.readyForVisit();
                }
                return run.isDueAt(state.currentTick);
            }
            return true;
        }
    };

    /** 约束 4：开机/合成需背包齐料（或已通过流式首波校验）；开箱取货需箱内确有余量且严禁误取未完成工序的在途产出。 */
    public static final SchedulingConstraint INVENTORY_AND_STOCK = new SchedulingConstraint() {
        @Override
        public String name() {
            return "INVENTORY_AND_STOCK";
        }

        @Override
        public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
            if (action instanceof PlannedAction.LoadMachine || action instanceof PlannedAction.CraftAtStation) {
                int idx = action.stageIndex();
                ProductionPlan.PlannedStage stage = snapshot.plan().stages.get(idx);
                // 若在起始快照已标记可直接开机/合成（例如流式首波，或运行期未展开每箱明细的快速快照），按快照可用性放行
                boolean rootTick = state.currentTick == snapshot.jobTick();
                SchedulingSnapshot.PendingStageView view = rootTick ? snapshot.pending(idx) : null;
                if (rootTick) {
                    if (view != null) {
                        if (!view.dependenciesComplete() || view.blockedByPowerOrTool() || !view.inputsPhysicallyAvailable()) {
                            return false;
                        }
                        if (view.canLoadNow()) return true;
                        if (!view.missingDeficits().isEmpty()) return false;
                        if (state.chestStocks.isEmpty()) return true;
                    } else if (snapshot.completedStageIndices() != null
                            || (state.chestStocks.isEmpty() && !snapshot.pendingStages().isEmpty())) {
                        return false;
                    }
                }
                Set<ItemKey> futureOutputs = rootTick
                        ? snapshot.inFlightOrFutureStageOutputs(state.completedStages)
                        : Set.of();
                for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
                    ItemKey key = req.getKey();
                    int need = req.getValue() == null ? 0 : req.getValue();
                    if (key == null || need <= 0) continue;
                    if (PlanningState.countMatching(state.bagStock, key) < need) {
                        // 若该项属于流体或未放入固体箱存快照的特化原料（如水桶/高温物品），且根节点已确认物理可用且绝非尚未产出的半成品，交由执行层处理
                        boolean unmodeledAtRoot = rootTick && view != null && view.inputsPhysicallyAvailable()
                                && !matchesAny(key, futureOutputs)
                                && (key.isFluid() || key.isSmelteryFluid() || !existsInAnyChest(state.chestStocks, key));
                        if (!unmodeledAtRoot) return false;
                    }
                }
                for (ItemKey tool : stage.requiredTools) {
                    if (tool != null && PlanningState.countMatching(state.bagStock, tool) < 1) {
                        boolean unmodeledAtRoot = rootTick && view != null && view.inputsPhysicallyAvailable()
                                && !matchesAny(tool, futureOutputs)
                                && !existsInAnyChest(state.chestStocks, tool);
                        if (!unmodeledAtRoot) return false;
                    }
                }
                return true;
            }
            if (action instanceof PlannedAction.FetchFromChest fetch) {
                if (fetch.itemsToTake().isEmpty() || snapshot.pauseNewDispatches()) return false;
                if (state.currentTick == snapshot.jobTick() && snapshot.completedStageIndices() != null) {
                    var view = snapshot.pending(fetch.primaryStageIndex());
                    if (view == null || view.blockedByPowerOrTool()) return false;
                    if (!fetch.prepareAhead() && (!view.dependenciesComplete() || !view.inputsPhysicallyAvailable()
                            || view.canLoadNow())) return false;
                    for (var entry : fetch.itemsToTake().entrySet()) {
                        if (entry.getValue() > view.missingDeficits().getOrDefault(entry.getKey(), 0)) return false;
                    }
                }
                Map<ItemKey, Integer> chest = state.chestStocks.get(fetch.chestPos());
                if (chest == null || chest.isEmpty()) return false;
                Set<ItemKey> inFlightOutputs = fetch.prepareAhead()
                        ? snapshot.inFlightOrFutureStageOutputs(state.completedStages)
                        : Set.of();
                for (Map.Entry<ItemKey, Integer> req : fetch.itemsToTake().entrySet()) {
                    ItemKey key = req.getKey();
                    int qty = req.getValue() == null ? 0 : req.getValue();
                    if (key == null || qty <= 0) return false;
                    if (PlanningState.countMatching(chest, key) < qty) return false;
                    if (fetch.prepareAhead() && matchesAny(key, inFlightOutputs)) return false;
                }
                return true;
            }
            return true;
        }
    };

    /** 约束 5：取货新增的背包槽位不得突破安全空槽底线，避免拼单或提前备料挤占机器收货格子；满包且存在可安全卸货箱时先卸货腾槽。 */
    public static final SchedulingConstraint BAG_SLOT_BUDGET = new SchedulingConstraint() {
        @Override
        public String name() {
            return "BAG_SLOT_BUDGET";
        }

        @Override
        public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
            if (action instanceof PlannedAction.FetchFromChest fetch) {
                int minSpare = fetch.prepareAhead()
                        ? PREPARE_AHEAD_MIN_SPARE_SLOTS
                        : REGULAR_FETCH_MIN_SPARE_SLOTS;
                int addedSlots = PlanningState.estimateAddedSlots(snapshot, state.bagStock, fetch.itemsToTake());
                return state.freeBagSlots - addedSlots >= minSpare;
            }
            if (action instanceof PlannedAction.DepositToChest deposit) {
                return deposit.chestPos() != null
                        && state.depositableBagSlots > 0
                        && deposit.expectedFreedSlots() > 0
                        && state.freeBagSlots < deposit.targetFreeSlots();
            }
            if (action instanceof PlannedAction.CollectMachine collect
                    && state.depositableBagSlots > 0 && snapshot.depositChestPos() != null) {
                var run = state.runningMachines.get(collect.stageIndex());
                if (run == null) return false;
                var cargo = PlanningState.collectionCargo(snapshot.plan().stages.get(collect.stageIndex()), run,
                        collect.preEmpty() && run.willSaturateOutputSlot() && !run.complete());
                return PlanningState.estimateAddedSlots(snapshot, state.bagStock, cargo) <= state.freeBagSlots;
            }
            return true;
        }
    };

    /**
     * 约束 6：容器/水桶防死锁约束（银行家安全留底）。
     * 若计划中仍有未完成工序同时要求“空容器 + 满容器”（例如 GTNH 混凝土桶同时消耗 1 空铁桶 + 1 铁水桶），
     * 则禁止打水/灌装工序把背包里最后一个空容器也灌满，防止出现“3 满 0 空”的物理死锁。
     */
    public static final SchedulingConstraint CONTAINER_SAFETY = new SchedulingConstraint() {
        @Override
        public String name() {
            return "CONTAINER_SAFETY";
        }

        @Override
        public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
            if (!(action instanceof PlannedAction.LoadMachine load)) return true;
            ProductionPlan.PlannedStage stage = snapshot.plan().stages.get(load.stageIndex());
            if (stage.recipe.kind != com.gtnhrts.production.recipe.RecipeStep.Kind.WATER_FILL) return true;
            if (stage.recipe.primaryOutput == null) return true;
            ItemKey filledKey = stage.recipe.primaryOutput;
            for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
                ItemKey emptyKey = req.getKey();
                int take = req.getValue() == null ? 0 : req.getValue();
                if (emptyKey == null || take <= 0) continue;
                int emptyAfter = PlanningState.countMatching(state.bagStock, emptyKey) - take;
                if (emptyAfter >= 1) continue;
                // 检查是否存在未完成工序同时依赖该空容器与该满容器
                for (ProductionPlan.PlannedStage other : snapshot.plan().stages) {
                    if (state.completedStages.contains(other.stageIndex)
                            || state.runningMachines.containsKey(other.stageIndex)) continue;
                    boolean needsEmpty = other.consumedInputs.keySet().stream()
                            .anyMatch(k -> k != null && k.matches(emptyKey));
                    boolean needsFilled = other.consumedInputs.keySet().stream()
                            .anyMatch(k -> k != null && k.matches(filledKey));
                    if (needsEmpty && needsFilled) {
                        return false;
                    }
                }
            }
            return true;
        }
    };

    /** 返回标准 6 组默认硬约束列表。 */
    public static List<SchedulingConstraint> defaults() {
        return List.of(
                DEPENDENCY,
                MACHINE_CAPACITY,
                MACHINE_TIMING,
                INVENTORY_AND_STOCK,
                BAG_SLOT_BUDGET,
                CONTAINER_SAFETY
        );
    }

    private static boolean existsInAnyChest(Map<com.gtnhrts.world.BlockPos3, Map<ItemKey, Integer>> chests, ItemKey key) {
        if (chests == null || chests.isEmpty() || key == null) return false;
        for (Map<ItemKey, Integer> stock : chests.values()) {
            if (PlanningState.countMatching(stock, key) > 0) return true;
        }
        return false;
    }

    private static boolean matchesAny(ItemKey candidate, Set<ItemKey> set) {
        for (ItemKey k : set) {
            if (k != null && (candidate.matches(k) || k.matches(candidate))) return true;
        }
        return false;
    }
}
