package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;

import java.util.LinkedHashMap;
import java.util.Map;

/** 一次真实点击的上限由容器和槽位决定。余液须能留在本机或取回，且不能额外开工。 */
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

    /**
     * 非管道供液的输入槽开局已有少量残液时，若配方受固体原料限产（绝不会超产）且原有残液严格小于本工序总需求
     * （必然会被本工序消耗干净），就允许超量倒入并在完工后精确抽回本次多倒的余液，避免把普通残液误判为外部供液管道。
     */
    public static boolean canReclaimOverfillWithInitialResidual(boolean piped,
                                                                boolean solidLimited,
                                                                int initialStandingMb,
                                                                int stageTotalFluidNeedMb) {
        if (piped) return false;
        if (initialStandingMb <= 0) return true;
        return solidLimited && initialStandingMb < stageTotalFluidNeedMb;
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
