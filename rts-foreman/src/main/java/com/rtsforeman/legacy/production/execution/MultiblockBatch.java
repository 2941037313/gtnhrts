package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 共用进料口的控制器按一个订单计产。每台按完整配方批次分料，共用口合计、独立口分投。 */
public final class MultiblockBatch {
    public final List<WorldStation> members;
    public final List<BlockPos3> buses;
    public final List<BlockPos3> outputBuses;
    public final List<BlockPos3> hatches;
    public final List<BlockPos3> outputs;
    private final Map<BlockPos3, Map<ItemKey, Integer>> remaining = new LinkedHashMap<>();

    static boolean canSplitInputs(ProductionPlan.PlannedStage stage) {
        return stage.batches > 0 && !stage.recipe.hasChancedInputs() && stage.requiredTools.isEmpty() && stage.recipe.controllerItems().isEmpty()
                && stage.consumedInputs.values().stream().allMatch(n -> n % stage.batches == 0);
    }

    /** Independent hatches can only share an order at whole-cell boundaries.
     * Keep the full batch together if even one fluid needs a fractional cell. */
    boolean needsSingleFeed(ProductionPlan.PlannedStage stage) {
        for (var entry : stage.consumedInputs.entrySet()) {
            if (!entry.getKey().isFluid() || entry.getValue() <= 0) continue;
            int amount = portion(entry.getKey());
            if (amount < entry.getValue() && amount % 1000 != 0) return true;
        }
        return false;
    }

    static boolean sameFeeds(WorldStation first, WorldStation other) {
        return !first.inputBuses.isEmpty()
                && new LinkedHashSet<>(first.inputBuses).equals(new LinkedHashSet<>(other.inputBuses))
                && new LinkedHashSet<>(first.inputHatches).equals(new LinkedHashSet<>(other.inputHatches));
    }

    MultiblockBatch(ProductionPlan.PlannedStage stage, List<WorldStation> machines) {
        members = List.copyOf(machines);
        var inputs = new LinkedHashSet<BlockPos3>();
        var itemOutputs = new LinkedHashSet<BlockPos3>();
        var fluids = new LinkedHashSet<BlockPos3>();
        var drains = new LinkedHashSet<BlockPos3>();
        boolean split = canSplitInputs(stage);
        for (int index = 0; index < machines.size(); index++) {
            WorldStation machine = machines.get(index);
            // 共用全部进料口时，带模具或不能整分的配方只投一次，仍须监控其余控制器和出口。
            int batches = split ? stage.batches / machines.size() + (index < stage.batches % machines.size() ? 1 : 0)
                    : (index == 0 ? stage.batches : 0);
            var amounts = new LinkedHashMap<ItemKey, Integer>();
            for (var entry : stage.consumedInputs.entrySet()) {
                amounts.put(entry.getKey(), split ? entry.getValue() / stage.batches * batches
                        : (index == 0 ? entry.getValue() : 0));
            }
            remaining.put(machine.pos, amounts);
            if (batches > 0) {
                inputs.addAll(machine.inputBuses);
                fluids.addAll(machine.inputHatches);
            }
            // 只要共用进料，实际开工的控制器就可能与分配份额不同。收货需覆盖所有物理出口。
            itemOutputs.addAll(machine.outputBuses);
            drains.addAll(machine.outputHatches);
        }
        buses = List.copyOf(inputs);
        outputBuses = List.copyOf(itemOutputs);
        hatches = List.copyOf(fluids);
        outputs = List.copyOf(drains);
    }

    public WorldStation owner(BlockPos3 port) {
        for (WorldStation member : members) {
            if (member.inputBuses.contains(port) || member.inputHatches.contains(port)
                    || member.outputBuses.contains(port) || member.outputHatches.contains(port)) return member;
        }
        return null;
    }

    /** 取料前按物理输入仓的可用份额选容器。同一个公共仓可以一次装入整组需求。 */
    public int portion(ItemKey fluid) {
        int total = 0;
        for (var budget : remaining.values()) total += budget.getOrDefault(fluid, 0);
        if (total <= 0) return Integer.MAX_VALUE;
        int divisor = 0;
        for (var hatch : hatches) {
            int amount = limit(hatch, fluid, total);
            if (amount == total) return total;
            while (amount > 0) {
                int rest = divisor % amount;
                divisor = amount;
                amount = rest;
            }
        }
        return divisor > 0 ? divisor : total;
    }

    /** 概率产物的本地补单沿用原总线和基线，从主控继续投料。 */
    void retry(Map<ItemKey, Integer> extra) {
        var budget = remaining.get(members.get(0).pos);
        extra.forEach((key, amount) -> budget.merge(key, amount, Integer::sum));
    }

    private boolean feeds(WorldStation member, BlockPos3 port, ItemKey key) {
        return (key.isFluid() ? member.inputHatches : member.inputBuses).contains(port);
    }

    public int limit(BlockPos3 port, ItemKey key, int totalRemaining) {
        int amount = 0;
        for (WorldStation member : members) {
            if (feeds(member, port, key)) amount += remaining.get(member.pos).getOrDefault(key, 0);
        }
        return Math.min(amount, totalRemaining);
    }

    public void accepted(BlockPos3 port, ItemKey key, int amount) {
        for (WorldStation member : members) {
            if (amount <= 0) return;
            if (!feeds(member, port, key)) continue;
            var budget = remaining.get(member.pos);
            int old = budget.getOrDefault(key, 0);
            int used = Math.min(old, amount);
            budget.put(key, old - used);
            amount -= used;
        }
    }
}
