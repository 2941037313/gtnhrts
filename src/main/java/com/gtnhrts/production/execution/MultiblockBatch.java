package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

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
    private final ItemKey sharedFeedFluid;
    private final int fluidPerBatch;
    private int spareFeedMb;
    private int sharedReturnMb;
    private final Map<BlockPos3, Integer> sharedReceived = new LinkedHashMap<>();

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
        return (!first.inputBuses.isEmpty() || !first.inputHatches.isEmpty())
                && new LinkedHashSet<>(first.inputBuses).equals(new LinkedHashSet<>(other.inputBuses))
                && new LinkedHashSet<>(first.inputHatches).equals(new LinkedHashSet<>(other.inputHatches));
    }

    /** 一次投料可被这两台中的任意一台完整接收。独立的用料仓室不能借用另一台的检查结果。 */
    public boolean feedAlreadyVerified(int index, ProductionPlan.PlannedStage stage) {
        WorldStation next = members.get(index);
        if (index == 0 || !next.isBlastFurnace() || !canSplitInputs(stage)) return false;
        boolean liquids = stage.consumedInputs.keySet().stream().anyMatch(ItemKey::isFluid);
        for (int i = 0; i < index; ++i) {
            WorldStation checked = members.get(i);
            if (checked.isBlastFurnace() && !next.inputBuses.isEmpty()
                    && checked.inputBuses.containsAll(next.inputBuses)
                    && (!liquids || !next.inputHatches.isEmpty() && checked.inputHatches.containsAll(next.inputHatches)))
                return true;
        }
        return false;
    }

    MultiblockBatch(ProductionPlan.PlannedStage stage, List<WorldStation> machines) {
        if (machines.isEmpty() || machines.stream().map(m -> m.pos).distinct().count() != machines.size())
            throw new IllegalArgumentException("批次中控制器重复或缺失");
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
        // 只有每台炉都能拿到同一份固体时，才可以让已注液的炉代做另一仓的整批任务。
        boolean shared = split && buses.size() == 1 && hatches.size() > 1
                && StageMetrics.canShareBlastFeed(stage.recipe) && ActiveMachineRun.hasSolidBatchLimit(stage)
                && stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid).count() == 1
                && members.stream().allMatch(m -> m.isBlastFurnace() && m.inputBuses.equals(buses)
                        && m.inputHatches.size() == 1);
        sharedFeedFluid = shared ? stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid)
                .findFirst().orElse(null) : null;
        fluidPerBatch = sharedFeedFluid == null ? 0 : stage.consumedInputs.get(sharedFeedFluid) / stage.batches;
    }

    public boolean canShareFeed(ItemKey key) {
        return fluidPerBatch > 0 && sharedFeedFluid.equals(key);
    }

    public int shareableExtra(ItemKey key, int quota, int transfer) {
        return canShareFeed(key) && transfer > quota ? (transfer - quota) / fluidPerBatch * fluidPerBatch : 0;
    }

    /** 共用同一条固体总线时，每台高炉实际完成的批次数可以不同，按整组核对多倒量。 */
    public int sharedReturnMb() { return sharedReturnMb; }
    public int sharedBatchMb() { return fluidPerBatch; }
    public String sharedFluid() { return sharedFeedFluid == null ? null : sharedFeedFluid.getFluidName(); }
    public int receivedAt(BlockPos3 hatch) { return sharedReceived.getOrDefault(hatch, 0); }

    public boolean canReturn(BlockPos3 hatch, int poured, int live) {
        int unclaimed = poured - receivedAt(hatch);
        return fluidPerBatch > 0 && hatches.contains(hatch) && live >= 0 && live <= sharedReturnMb
                && live <= unclaimed && (unclaimed - live) % fluidPerBatch == 0;
    }

    public void received(BlockPos3 hatch, int amount) {
        if (!hatches.contains(hatch) || amount <= 0 || amount > sharedReturnMb)
            throw new IllegalArgumentException("Unexpected shared return");
        sharedReturnMb -= amount;
        sharedReceived.merge(hatch, amount, Math::addExact);
    }

    /** 按背包实扣记账。先保留各仓配额，只有确实多注入的整批量可以改派。 */
    public int confirmPour(BlockPos3 hatch, ItemKey key, int outstanding, int poured) {
        int quota = limit(hatch, key, outstanding);
        if (quota <= 0 || poured <= 0) return 0;
        int credited = Math.min(poured, quota);
        accepted(hatch, key, credited);
        if (canShareFeed(key)) sharedReturnMb = Math.addExact(sharedReturnMb, poured - credited);
        int extra = shareableExtra(key, credited, poured);
        if (extra > 0) {
            spareFeedMb = (int) Math.min(outstanding - credited, (long) spareFeedMb + extra);
        }
        return credited;
    }

    /** 仅在当前仓无法直灌时改派。物理注入记录仍留在原仓，不能再次抵扣或挪给下一工序。 */
    public int reassignToFedFurnaces(BlockPos3 hatch, ItemKey key, int outstanding) {
        if (!canShareFeed(key) || spareFeedMb <= 0) return 0;
        int amount = Math.min(spareFeedMb, limit(hatch, key, outstanding)) / fluidPerBatch * fluidPerBatch;
        accepted(hatch, key, amount);
        spareFeedMb -= amount;
        sharedReturnMb -= amount;
        return amount;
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
        spareFeedMb = 0;
        var budget = remaining.get(members.get(0).pos);
        extra.forEach((key, amount) -> budget.merge(key, amount, Math::addExact));
    }

    private boolean feeds(WorldStation member, BlockPos3 port, ItemKey key) {
        return (key.isFluid() ? member.inputHatches : member.inputBuses).contains(port);
    }

    public int limit(BlockPos3 port, ItemKey key, int totalRemaining) {
        int amount = 0;
        for (WorldStation member : members) {
            if (feeds(member, port, key)) amount += remaining.get(member.pos).getOrDefault(key, 0);
        }
        return Math.max(0, Math.min(amount, totalRemaining));
    }

    public void accepted(BlockPos3 port, ItemKey key, int amount) {
        if (amount < 0 || amount > limit(port, key, Integer.MAX_VALUE))
            throw new com.gtnhrts.production.execution.gui.ClickReceipts.Hold("总线或仓室实收超过本批配额 @" + port);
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
