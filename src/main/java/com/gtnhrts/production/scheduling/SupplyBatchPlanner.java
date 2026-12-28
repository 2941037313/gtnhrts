package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 跨工序物流拼单与闲时提前备料规划器（纯 Java 零副作用）。
 *
 * <p>聚焦于纯物流效率优化（不包含任何特定机器的燃料特判，熔炉统一视为自动补燃的单输入单输出机器）：
 * <ul>
 *   <li><b>机器加工期提前备下游静态料（Idle Prepare-Ahead）</b>：
 *       当所有前沿工序都在等待运行中机器产出、人物本将进入空等时，扫描下游工序所需的<b>静态非在途原料与工具</b>
 *       （严格排除任何未完成上游工序即将产出的中间半成品），在不挤占安全收货空槽的前提下提前前往最佳仓库备入背包，
 *       并朝最快完工的机器站位候命。</li>
 * </ul>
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
            if (r.collectPos() == null || WorldStation.isZeroWalkVirtualStorage(r.collectPos())) continue;
            if (soonest == null || r.nextCheckTick() < soonest.nextCheckTick()) {
                soonest = r;
            }
        }
        return soonest != null ? soonest.collectPos() : null;
    }

    public static BlockPos3 findNearestRunningMachinePos(List<SchedulingSnapshot.RunningMachineView> running,
                                                         BlockPos3 playerFeet) {
        if (running == null || running.isEmpty()) return null;
        BlockPos3 nearest = null;
        double bestDist = Double.MAX_VALUE;
        for (SchedulingSnapshot.RunningMachineView r : running) {
            BlockPos3 pos = r.collectPos();
            if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) continue;
            double d = r.distanceFrom(playerFeet);
            if (d < bestDist) {
                bestDist = d;
                nearest = pos;
            }
        }
        return nearest;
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
