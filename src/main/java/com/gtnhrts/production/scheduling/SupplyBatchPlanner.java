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
    /** Cover the next machine check at most. ETA affects preparation only, never a receipt. */
    public static final long PREPARE_WINDOW_TICKS = 300L;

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
        var ordered = snapshot.pendingStages().stream()
                .filter(p -> !p.dependenciesComplete() && p.dependenciesRunningOrComplete() && !p.blockedByPowerOrTool())
                .sorted(Comparator.comparingInt(SchedulingSnapshot.PendingStageView::dependencyLayer)
                        .thenComparingInt(SchedulingSnapshot.PendingStageView::stageIndex))
                .toList();
        for (var view : ordered) {
            if (!nearDelivery(snapshot, view.stage(), completedStageIndices)) continue;
            var wanted = new LinkedHashMap<ItemKey, Integer>();
            int slots = 0;
            for (var entry : view.missingDeficits().entrySet()) {
                var key = entry.getKey();
                int count = entry.getValue();
                if (count <= 0 || key.isFluid() || key.isSmelteryFluid() || isProducedByFutureStage(key, futureOutputs))
                    continue;
                if (count > MAX_PREPARE_AHEAD_SOLID_QTY) {
                    slots = Integer.MAX_VALUE;
                    break;
                }
                slots += snapshot.spaceFor(key, isToolInPlan(snapshot.plan(), key) ? 1 : 64).slots(count);
                wanted.put(key, count);
            }
            if (wanted.isEmpty() || slots > freeSlots - MIN_SPARE_SLOTS_AFTER_PREPARE_AHEAD) continue;
            BlockPos3 best = null;
            double shortest = Double.MAX_VALUE;
            for (var storage : snapshot.storageSnapshots().entrySet()) {
                var pos = storage.getKey();
                if (pos == null || wanted.entrySet().stream().anyMatch(e ->
                        countMatching(storage.getValue(), e.getKey()) < e.getValue())) continue;
                double cost = distance(snapshot.playerFeet(), pos);
                if (cost < shortest) {
                    best = pos;
                    shortest = cost;
                }
            }
            if (best == null) continue;
            var trace = traceBuilder != null ? traceBuilder : DecisionTrace.builder();
            trace.select(view.stageIndex(), "PREPARE_AHEAD");
            return new DispatchIntent.FetchSupplies(best, wanted, view.stageIndex(), true,
                    findSoonestFinishingMachinePos(snapshot.runningMachines()), trace.build("PREPARE_AHEAD"));
        }
        return null;
    }

    private static boolean nearDelivery(SchedulingSnapshot snapshot, ProductionPlan.PlannedStage stage,
                                        Set<Integer> completed) {
        boolean waiting = false;
        for (int dep : stage.dependsOn) {
            if (completed.contains(dep)) continue;
            var producer = snapshot.runningMachines().stream().filter(r -> r.stageIndex() == dep).findFirst().orElse(null);
            if (producer == null || !producer.workingInWorld() || producer.readyForVisit() || producer.needsTopUp()
                    || producer.estimatedFinishTick() - snapshot.jobTick() > PREPARE_WINDOW_TICKS) return false;
            waiting = true;
        }
        return waiting;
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
