package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 跨工序物流合批与闲时提前备料规划器（纯 Java 零副作用）。
 *
 * <p>集中落地两项核心物流效率优化：
 * <ol>
 *   <li><b>整单熔炉燃料合批（Whole-Order Furnace Fuel Batching）</b>：
 *       当为某台原版熔炉开箱取燃料时，一次性统计整张计划中其余尚未启动的 {@link StationType#VANILLA_FURNACE}
 *       工序所需的总燃烧热值（tick），在背包槽位预算与箱内可用未预留存量允许范围内一趟拿齐整单燃料，消除多炉逐台折返取煤；</li>
 *   <li><b>机器加工期提前备下游料（Idle Prepare-Ahead）</b>：
 *       当所有前沿工序都在等待运行中机器产出、人物本将进入空等时，扫描下游工序所需的<b>静态非在途原料与工具</b>
 *       （严格排除任何未完成上游工序即将产出的中间半成品），提前前往最佳仓库备入背包，并朝最快完工的机器站位候命。</li>
 * </ol>
 */
public final class SupplyBatchPlanner {
    /** 触发闲时提前备料所需的最低背包空闲格数，避免在背包紧张时挤占即将出炉产物的收货空间。 */
    public static final int MIN_FREE_SLOTS_FOR_PREPARE_AHEAD = 8;
    /** 闲时提前备料后仍须保留的安全空槽底线。 */
    public static final int MIN_SPARE_SLOTS_AFTER_PREPARE_AHEAD = 6;
    /** 单次闲时备料单品固体上限。 */
    public static final int MAX_PREPARE_AHEAD_SOLID_QTY = 256;

    private SupplyBatchPlanner() {}

    /**
     * 统计计划中除 {@code currentStageIdx}、已完成工序和运行中工序之外，其余所有待启动原版熔炉工序还需要的总燃烧 tick 数。
     */
    public static long computeRemainingOtherFurnaceBurnTicks(ProductionPlan plan,
                                                             boolean[] completedStages,
                                                             Set<Integer> runningStageIndices,
                                                             int currentStageIdx) {
        if (plan == null || plan.stages == null) return 0L;
        long totalBurnTicks = 0L;
        for (ProductionPlan.PlannedStage stage : plan.stages) {
            int idx = stage.stageIndex;
            if (idx == currentStageIdx) continue;
            if (completedStages != null && idx >= 0 && idx < completedStages.length && completedStages[idx]) continue;
            if (runningStageIndices != null && runningStageIndices.contains(idx)) continue;
            if (stage.station == null || stage.station.type != StationType.VANILLA_FURNACE) continue;
            long batches = Math.max(0, stage.batches);
            long perBatchTicks = Math.max(1, stage.recipe.durationTicks);
            totalBurnTicks += batches * perBatchTicks;
        }
        return totalBurnTicks;
    }

    /**
     * 在当前取料单已选定某种熔炉燃料（单件热值 {@code burnTicksPerItem}、堆叠上限 {@code maxStackSize}）时，
     * 计算为了覆盖整单其余待启动熔炉（{@code additionalBurnTicksNeeded}）应当在本次同箱顺手多拿后的目标总件数。
     */
    public static int computeWholeOrderFuelFetchTarget(int primaryStageFuelPlanned,
                                                       long additionalBurnTicksNeeded,
                                                       int burnTicksPerItem,
                                                       int availableUnreservedInChest,
                                                       int maxStackSize,
                                                       int extraSlotBudget) {
        int base = Math.max(0, primaryStageFuelPlanned);
        if (additionalBurnTicksNeeded <= 0L || burnTicksPerItem <= 0 || availableUnreservedInChest <= base) {
            return base;
        }
        int safeStack = Math.max(1, maxStackSize);
        long extraItemsWanted = (additionalBurnTicksNeeded + burnTicksPerItem - 1L) / burnTicksPerItem;
        long desiredTotal = Math.min(availableUnreservedInChest,
                Math.min(MAX_PREPARE_AHEAD_SOLID_QTY, (long) base + extraItemsWanted));
        if (desiredTotal <= base) return base;

        int slotsBefore = base > 0 ? Math.max(1, (base + safeStack - 1) / safeStack) : 0;
        int maxSlots = slotsBefore + Math.max(0, extraSlotBudget);
        if (maxSlots <= 0) return base;
        int maxBySlots = maxSlots * safeStack;
        return (int) Math.max(base, Math.min(desiredTotal, maxBySlots));
    }

    /**
     * 在没有立即可启动/收货的机器工序、且至少有一台机器正在后台运行时，规划一次“闲时提前备下游静态原料”意图。
     * 若无安全可备物料或所有下游静态物料已在背包中，返回 {@code null}。
     */
    public static DispatchIntent.FetchSupplies planIdlePrepareAhead(SchedulingSnapshot snapshot,
                                                                    Set<Integer> completedStageIndices,
                                                                    DecisionTrace.Builder traceBuilder) {
        if (snapshot == null || snapshot.pauseNewDispatches() || snapshot.runningMachines().isEmpty()) {
            return null;
        }
        int freeSlots = snapshot.freeBagSlots();
        if (freeSlots < MIN_FREE_SLOTS_FOR_PREPARE_AHEAD || snapshot.storageSnapshots().isEmpty()) {
            return null;
        }

        Set<ItemKey> futureOutputs = snapshot.inFlightOrFutureStageOutputs(completedStageIndices);
        Map<ItemKey, Integer> wantedStatic = new LinkedHashMap<>();
        int primaryDownstreamStage = -1;

        // 优先为“前置工序正在机器里跑”的紧邻下游备料，其次再看更远层级的工序
        List<SchedulingSnapshot.PendingStageView> ordered = snapshot.pendingStages().stream()
                .filter(p -> !p.dependenciesComplete())
                .sorted(Comparator.comparing((SchedulingSnapshot.PendingStageView p) -> !p.dependenciesRunningOrComplete())
                        .thenComparingInt(SchedulingSnapshot.PendingStageView::dependencyLayer)
                        .thenComparingInt(SchedulingSnapshot.PendingStageView::stageIndex))
                .toList();

        for (SchedulingSnapshot.PendingStageView view : ordered) {
            for (Map.Entry<ItemKey, Integer> e : view.missingDeficits().entrySet()) {
                ItemKey key = e.getKey();
                int deficit = e.getValue() == null ? 0 : e.getValue();
                if (key == null || deficit <= 0 || key.isFluid() || key.isSmelteryFluid()) continue;
                if (isProducedByFutureStage(key, futureOutputs)) continue;
                wantedStatic.merge(key, Math.min(MAX_PREPARE_AHEAD_SOLID_QTY, deficit),
                        (a, b) -> (int) Math.min(MAX_PREPARE_AHEAD_SOLID_QTY, (long) a + b));
                if (primaryDownstreamStage < 0) {
                    primaryDownstreamStage = view.stageIndex();
                }
            }
        }
        if (wantedStatic.isEmpty()) {
            return null;
        }

        // 挑选命中下游静态缺口种类最多、距离最近的仓库
        BlockPos3 bestChest = null;
        int bestMatches = 0;
        double bestDist = Double.MAX_VALUE;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : snapshot.storageSnapshots().entrySet()) {
            BlockPos3 pos = entry.getKey();
            Map<ItemKey, Integer> stock = entry.getValue();
            if (pos == null || stock == null || stock.isEmpty()) continue;
            int matches = 0;
            for (ItemKey wantKey : wantedStatic.keySet()) {
                if (countMatching(stock, wantKey) > 0) matches++;
            }
            if (matches <= 0) continue;
            double dist = distance(snapshot.playerFeet(), pos);
            if (matches > bestMatches || (matches == bestMatches && dist < bestDist - 1.0E-6D)) {
                bestMatches = matches;
                bestDist = dist;
                bestChest = pos;
            }
        }
        if (bestChest == null) {
            return null;
        }

        int slotBudget = freeSlots - MIN_SPARE_SLOTS_AFTER_PREPARE_AHEAD;
        if (slotBudget <= 0) return null;

        Map<ItemKey, Integer> chestStock = snapshot.storageSnapshots().get(bestChest);
        Map<ItemKey, Integer> takeList = new LinkedHashMap<>();
        int usedSlots = 0;
        for (Map.Entry<ItemKey, Integer> want : wantedStatic.entrySet()) {
            if (usedSlots >= slotBudget) break;
            ItemKey key = want.getKey();
            int avail = countMatching(chestStock, key);
            if (avail <= 0) continue;
            int take = Math.min(want.getValue(), avail);
            // 保守按 64 堆叠（工具按 1 格）估算新增槽位，绝不超占预留空槽
            boolean likelySingleTool = want.getValue() == 1 && isToolInPlan(snapshot.plan(), key);
            int stackCap = likelySingleTool ? 1 : 64;
            int slotsNeeded = Math.max(1, (take + stackCap - 1) / stackCap);
            if (usedSlots + slotsNeeded > slotBudget) {
                int remainSlots = slotBudget - usedSlots;
                if (remainSlots <= 0) break;
                take = Math.min(take, remainSlots * stackCap);
                slotsNeeded = remainSlots;
            }
            if (take > 0) {
                takeList.put(key, take);
                usedSlots += slotsNeeded;
            }
        }
        if (takeList.isEmpty()) {
            return null;
        }

        BlockPos3 standbyHint = findSoonestFinishingMachinePos(snapshot.runningMachines());
        DecisionTrace.Builder tb = traceBuilder != null ? traceBuilder : DecisionTrace.builder();
        tb.select(primaryDownstreamStage, "PREPARE_AHEAD");
        return new DispatchIntent.FetchSupplies(
                bestChest,
                takeList,
                primaryDownstreamStage,
                true,
                standbyHint,
                tb.build("PREPARE_AHEAD"));
    }

    public static BlockPos3 findSoonestFinishingMachinePos(List<SchedulingSnapshot.RunningMachineView> running) {
        if (running == null || running.isEmpty()) return null;
        SchedulingSnapshot.RunningMachineView soonest = null;
        for (SchedulingSnapshot.RunningMachineView r : running) {
            if (r.collectPos() == null) continue;
            if (soonest == null || r.nextCheckTick() < soonest.nextCheckTick()) {
                soonest = r;
            }
        }
        return soonest != null ? soonest.collectPos() : null;
    }

    private static boolean isProducedByFutureStage(ItemKey candidate, Set<ItemKey> futureOutputs) {
        if (futureOutputs == null || futureOutputs.isEmpty()) return false;
        for (ItemKey out : futureOutputs) {
            if (out != null && (candidate.matches(out) || out.matches(candidate))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isToolInPlan(ProductionPlan plan, ItemKey key) {
        if (plan == null || plan.stages == null) return false;
        for (ProductionPlan.PlannedStage s : plan.stages) {
            for (ItemKey tool : s.requiredTools) {
                if (tool != null && (tool.matches(key) || key.matches(tool))) return true;
            }
        }
        return false;
    }

    private static int countMatching(Map<ItemKey, Integer> stock, ItemKey target) {
        if (stock == null || stock.isEmpty() || target == null) return 0;
        long sum = 0L;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0 && e.getKey().matches(target)) {
                sum += e.getValue();
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    private static double distance(BlockPos3 a, BlockPos3 b) {
        if (a == null || b == null) return 0.0D;
        if (WorldStation.isZeroWalkVirtualStorage(a) || WorldStation.isZeroWalkVirtualStorage(b)) return 0.0D;
        return Math.sqrt(a.distSq(b));
    }
}
