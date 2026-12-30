package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;

import java.util.LinkedHashMap;
import java.util.Map;

/** 按真实槽位和容器限量投液。末只普通单元另按实际消耗核算额外批次。 */
public record FluidDelivery(int perBatch, boolean solidLimited) {
    public static FluidDelivery forInput(ProductionPlan.PlannedStage stage, String name) {
        int total = 0;
        for (var entry : stage.consumedInputs.entrySet()) {
            ItemKey key = entry.getKey();
            if (key.isFluid() && key.getFluidName().equalsIgnoreCase(name)) {
                total = entry.getValue();
                break;
            }
        }
        // 概率输入按估算量备料，不能据此证明余量不够再开一批。
        if (stage.batches <= 0 || stage.recipe.hasChancedInputs()) return new FluidDelivery(0, false);
        return new FluidDelivery(total % stage.batches == 0 ? total / stage.batches : 0,
                ActiveMachineRun.hasSolidBatchLimit(stage));
    }

    public boolean withinBatch(int need, int transfer) {
        if (need <= 0 || transfer <= 0) return false;
        return transfer <= need || solidLimited || transfer - need < perBatch;
    }

    public boolean accepts(int need, int transfer, boolean safeRemainder, boolean independent) {
        if (!withinBatch(need, transfer)) return false;
        return transfer <= need || safeRemainder && independent;
    }

    /** 只给独立单机的单一流体输入收尾。固定配方和实际单元决定上限，整只量子缸不享受这个例外。 */
    public static boolean ordinaryCellRecipe(ProductionPlan.PlannedStage stage, ItemKey input) {
        return stage.station != null && stage.station.type == com.gtnhrts.world.StationType.GT_SINGLEBLOCK
                && stage.recipe.kind == com.gtnhrts.production.recipe.RecipeStep.Kind.GT_MACHINE
                && stage.recipe.primaryOutputCount > 0
                && (stage.recipe.primaryOutput.isFluid() || !stage.station.solidifierProxy
                        && stage.recipe.extraOutputs.isEmpty() && stage.recipe.supplied().isEmpty())
                && stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()
                && stage.consumedInputs.size() == 1 && stage.consumedInputs.containsKey(input)
                && input.isFluid() && !stage.recipe.piped(input.getFluidName())
                && forInput(stage, input.getFluidName()).perBatch > 0;
    }

    public boolean ordinaryTail(int need, int amount) {
        return need > 0 && perBatch > 0 && amount > need && amount <= 1000 && amount - need >= perBatch;
    }

    /** 单元多出的部分还可以再开几批。只能核销整批且不超过本次多倒的量。 */
    public int extraBatches(int surplus, int remaining) {
        int used = surplus - remaining;
        return perBatch <= 0 || surplus < 0 || remaining < 0 || used < 0
                || used % perBatch != 0 ? -1 : used / perBatch;
    }

    /** 有固定耗量的独立单机可在开窗后按实测容量、开关和回抽能力控量。 */
    public static boolean controlledInput(ProductionPlan.PlannedStage stage, ItemKey input) {
        return ordinaryCellRecipe(stage, input) && stage.recipe.supplied().isEmpty()
                && !stage.station.solidifierProxy;
    }

    public static boolean canReclaimOverfillWithInitialResidual(boolean piped, int initial, int total) {
        return !piped && initial >= 0 && initial < total;
    }

    /** 只认本次真正投入且未计入配方的量。相同流体在不同物理仓内分别归还。 */
    public static final class Returns {
        private final Map<BlockPos3, Map<String, Integer>> pending = new LinkedHashMap<>();

        public void poured(BlockPos3 port, String fluid, int amount, int used) {
            if (amount <= used) return;
            pending.computeIfAbsent(port, ignored -> new LinkedHashMap<>())
                    .merge(fluid.toLowerCase(java.util.Locale.ROOT), amount - used, Math::addExact);
        }

        public boolean pending() { return !pending.isEmpty(); }
        public java.util.Set<BlockPos3> ports() { return java.util.Set.copyOf(pending.keySet()); }
        public Map<String, Integer> at(BlockPos3 port) { return pending.getOrDefault(port, Map.of()); }

        public void received(BlockPos3 port, String fluid, int amount) {
            settle(port, fluid, amount, 0);
        }

        /** 已耗用的整批量只冲减原口欠退量，不能作为容器实收或重新变成投料需求。 */
        public void settle(BlockPos3 port, String fluid, int received, int consumed) {
            int amount = received + consumed;
            String name = fluid.toLowerCase(java.util.Locale.ROOT);
            int expected = at(port).getOrDefault(name, 0);
            if (amount <= 0 || amount > expected) throw new IllegalArgumentException("Unexpected fluid return");
            if (expected > amount) pending.get(port).put(name, expected - amount);
            else {
                pending.get(port).remove(name);
                if (pending.get(port).isEmpty()) pending.remove(port);
            }
        }
    }
}
