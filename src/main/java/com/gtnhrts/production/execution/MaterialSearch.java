package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 每次只回访一个有线索的控制器。交给原调度重新检查背包和库存，避免按旧产量补单。 */
final class MaterialSearch {
    private MaterialSearch() {}

    static Map<ItemKey, Integer> intermediates(ProductionPlan plan, Map<String, String> pins) {
        var items = new LinkedHashMap<ItemKey, Integer>();
        if (plan.rootTree == null) return items;
        // 先查靠近成品的分支。每轮只找一种，实收后整单重算，原料和它能替代的半成品不会一起取。
        var queue = new ArrayDeque<>(plan.rootTree.children);
        while (!queue.isEmpty()) {
            var node = queue.remove();
            queue.addAll(node.children);
            int need = node.requiredCount - node.fromStockCount - node.fromEarlierStages;
            if (node.item != null && node.recipe != null && node.batches > 0 && need > 0
                    && !plan.isProduct(node.item) && !node.item.isSmelteryFluid() && ProductionQueue.useStock(pins, node.item))
                items.merge(node.item, need, StageSupplies::add);
        }
        return items;
    }

    record Visit(BlockPos3 pos, ItemKey item, boolean revisit) {}

    /** 只从本次读数和已投未收的索引选址，历史经过不代表尚有余料。 */
    static MachineRecoveryHarvestAction next(Map<ItemKey, Integer> wanted, Set<Visit> visited,
            Set<BlockPos3> occupied, Map<ItemKey, Integer> reserved) {
        if (wanted.isEmpty()) return null;
        var registry = StationRegistry.get();
        var readings = WorkshopObservations.get();
        var candidates = new LinkedHashSet<>(readings.observedControllers());
        var pending = registry.pendingOutputs(wanted.keySet(), occupied, true);
        candidates.addAll(pending);
        Visit best = null;
        int priority = 0;
        for (var pos : candidates) {
            if (occupied.contains(pos)) continue;
            var station = registry.getRecoveryStation(pos);
            if (station == null || !supported(station) || MachineDispatch.usesOccupiedPort(station, occupied)) continue;
            var live = readings.sample(station);
            var outputs = new LinkedHashSet<ItemKey>();
            var inputs = new LinkedHashSet<ItemKey>();
            if (live != null && !live.conflict()) {
                for (var entry : live.current().outputs()) outputs.add(entry.key());
                if (!Boolean.TRUE.equals(live.current().work().active()))
                    for (var entry : live.current().inputs()) inputs.add(entry.key());
            }
            for (var port : station.outputBuses) addObserved(port, outputs);
            for (var port : station.outputHatches) addObserved(port, outputs);
            for (var item : wanted.keySet()) {
                var visit = new Visit(pos, item, false);
                if (wanted.get(item) <= 0 || visited.contains(visit)) continue;
                int score = outputs.contains(item) ? 5 : inputs.contains(item) ? 4
                        : pending.contains(pos) && registry.pendingOutput(station, item) ? 3
                        : 0;
                if (score > priority) {
                    priority = score;
                    best = visit;
                }
            }
        }
        if (best == null) return null;
        visited.add(best);
        return MachineRecoveryHarvestAction.findMaterials(best.pos, best.item, wanted.get(best.item), reserved);
    }

    private static void addObserved(BlockPos3 pos, Set<ItemKey> items) {
        var contents = WorkshopObservations.get().contents(pos);
        if (contents != null) for (var entry : contents.entries()) items.add(entry.key());
    }

    private static boolean supported(WorldStation station) {
        return station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK
                || station.type == StationType.VANILLA_FURNACE || station.type == StationType.ENDER_IO
                || station.type == StationType.RAILCRAFT_COKE_OVEN;
    }

    // 可立即使用的来源均已查过，才等有连续进度且预计产物匹配的这一炉。每处至多一次。
    static MachineRecoveryHarvestAction revisit(Map<ItemKey, Integer> wanted, Set<Visit> visited,
            Set<BlockPos3> occupied, Map<ItemKey, Integer> reserved) {
        if (wanted.isEmpty()) return null;
        for (var pos : WorkshopObservations.get().observedControllers()) {
            if (occupied.contains(pos)) continue;
            var station = StationRegistry.get().getRecoveryStation(pos);
            if (station == null || !supported(station) || MachineDispatch.usesOccupiedPort(station, occupied)) continue;
            for (var item : wanted.keySet()) {
                long ticks = MachineRecoveryHarvestAction.batchTicks(station, item);
                if (wanted.get(item) <= 0 || ticks == 0 || !visited.add(new Visit(pos, item, true))) continue;
                visited.add(new Visit(pos, item, false));
                return MachineRecoveryHarvestAction.findMaterials(pos, item, wanted.get(item), reserved).awaitBatch(ticks);
            }
        }
        return null;
    }
}
