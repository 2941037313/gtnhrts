package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.BitSet;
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
    public final boolean independentBlastFeeds;
    private final Map<BlockPos3, Map<ItemKey, Integer>> remaining = new LinkedHashMap<>();
    private final ItemKey sharedFeedFluid;
    private final int fluidPerBatch;
    private int spareFeedMb;
    private int sharedReturnMb;
    private final Map<BlockPos3, Integer> sharedSettled = new LinkedHashMap<>();

    static boolean canSplitInputs(ProductionPlan.PlannedStage stage) {
        return stage.batches > 0 && !stage.recipe.hasChancedInputs() && stage.requiredTools.isEmpty() && stage.recipe.controllerItems().isEmpty()
                && stage.consumedInputs.values().stream().allMatch(n -> n % stage.batches == 0);
    }

    boolean needsSingleFeed(ProductionPlan.PlannedStage stage) {
        for (var entry : stage.consumedInputs.entrySet()) {
            if (!entry.getKey().isFluid() || entry.getValue() <= 0) continue;
            int amount = portion(entry.getKey());
            if (amount < entry.getValue() && amount % 1000 != 0) return true;
        }
        return false;
    }

    /** 取料和派工都按当时的实物复核。没有分装证据时先取整批，取回后仍可并行。 */
    boolean allocateBlastFeeds(ProductionPlan.PlannedStage stage, Minecraft mc, JobReservations reservations) {
        var inventory = ProductionInventory.slots(mc.thePlayer.inventory.mainInventory);
        var reserved = reservations.playerReservationsForStage(stage);
        var demand = reservations.protectedIngredients();
        for (var entry : stage.consumedInputs.entrySet()) {
            var key = entry.getKey();
            if (!key.isFluid() || entry.getValue() <= 0) continue;
            int total = entry.getValue();
            int first = limit(hatches.get(0), key, total);
            int keep = Math.max(0, demand.getOrDefault(key, 0) - total);
            var cells = availableCells(inventory, reserved, key);
            if (nextPour(cells, first, total - first, keep) != null) return true;
            // 例如两只 5000 L 不适合原来的 6+4。仅在投料前按整批一起改分粉和液体。
            int unit = total / stage.batches;
            for (int amount : cells.keySet()) {
                if (amount >= total || amount % unit != 0 || nextPour(cells, amount, total - amount, keep) == null)
                    continue;
                int batches = amount / unit;
                allocate(stage, hatches.get(0), batches);
                allocate(stage, hatches.get(1), stage.batches - batches);
                return true;
            }
            return false;
        }
        return true;
    }

    private void allocate(ProductionPlan.PlannedStage stage, BlockPos3 hatch, int batches) {
        var side = members.stream().filter(m -> m.inputHatches.contains(hatch)).toList();
        for (int i = 0; i < side.size(); i++) {
            int count = batches / side.size() + (i < batches % side.size() ? 1 : 0);
            remaining.get(side.get(i).pos).replaceAll((key, old) -> stage.consumedInputs.get(key) / stage.batches * count);
        }
    }

    public record Pour(int unit, int count, Pour previous) {}

    public static Pour nextPour(List<ItemStack> inventory, Map<ItemKey, Integer> reserved, ItemKey key,
                                int need, int other, int keep) {
        return nextPour(availableCells(inventory, reserved, key), need, other, keep);
    }

    /** 选路只比较实有的整罐。开窗后仍按该仓实际空位决定能倒多少。 */
    public static boolean preferOtherHatch(List<ItemStack> inventory, Map<ItemKey, Integer> reserved, ItemKey key,
                                           int near, int other, int keep) {
        if (other <= 0 || near == other) return false;
        var cells = availableCells(inventory, reserved, key);
        return cells.containsKey(other) && !cells.containsKey(near) && availableVolume(cells) - keep >= other;
    }

    private static long availableVolume(Map<Integer, Integer> cells) {
        return cells.entrySet().stream().mapToLong(e -> (long) e.getKey() * e.getValue()).sum();
    }

    private static Map<Integer, Integer> availableCells(List<ItemStack> inventory, Map<ItemKey, Integer> reserved, ItemKey key) {
        var held = new LinkedHashMap<>(reserved);
        var cells = new java.util.TreeMap<Integer, Integer>(java.util.Comparator.reverseOrder());
        for (var stack : inventory) {
            if (stack == null || !ItemKeyAdapter.canSupplyMachineFluid(stack)) continue;
            var liquid = ItemKeyAdapter.getContainedFluid(stack);
            if (liquid == null || !key.getFluidName().equalsIgnoreCase(liquid.getFluid().getName())) continue;
            int count = ProductionInventory.availableInStack(stack, held);
            if (count <= 0) continue;
            cells.merge(liquid.amount, count, Integer::sum);
        }
        return cells;
    }

    /** 两侧以相同顺序试分实物。先从副本中扣掉已选整只容器，不能拿同一只单元证明两边都够。 */
    private static Pour nextPour(Map<Integer, Integer> cells, int need, int other, int keep) {
        long budget = availableVolume(cells) - keep;
        if (budget < (long) need + other) return null;
        if (other <= 0) return choose(cells, need, budget);
        var first = choose(cells, Math.max(need, other), budget - Math.min(need, other));
        if (first == null) return null;
        var left = new LinkedHashMap<>(cells);
        for (var used = first; used != null; used = used.previous) {
            if (left.merge(used.unit, -used.count, Integer::sum) == 0) left.remove(used.unit);
            budget -= (long) used.unit * used.count;
        }
        var second = choose(left, Math.min(need, other), budget);
        return second == null || need < other ? second : first;
    }

    /** 优先凑准配额。选择最小尾数时，开窗后仍要核实仓容和回抽能力。 */
    private static Pour choose(Map<Integer, Integer> cells, int need, long limit) {
        if (cells.containsKey(need)) return new Pour(need, 1, null);
        record Sum(int amount, Pour pours) {}
        var seen = new BitSet();
        var sums = new ArrayList<Sum>();
        sums.add(new Sum(0, null));
        long best = Long.MAX_VALUE;
        Pour choice = null;
        int remainingTypes = cells.size();
        for (var cell : cells.entrySet()) {
            int unit = cell.getKey();
            boolean last = --remainingTypes == 0;
            // 固定这一轮开始时的长度，新增组合不能再用同一批容器。最后一种装量只试刚够的只数。
            for (int i = 0, size = sums.size(); i < size; i++) {
                var start = sums.get(i);
                int first = last ? 1 + (need - start.amount - 1) / unit : 1;
                for (int n = first; n <= cell.getValue(); n++) {
                    long total = start.amount + (long) n * unit;
                    if (total >= need) {
                        if (total == need) return new Pour(unit, n, start.pours);
                        if (total <= limit && total < best) {
                            best = total;
                            choice = new Pour(unit, n, start.pours);
                        }
                        break;
                    }
                    if (!seen.get((int) total)) {
                        seen.set((int) total);
                        sums.add(new Sum((int) total, new Pour(unit, n, start.pours)));
                    }
                }
            }
        }
        return choice;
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
        independentBlastFeeds = split && buses.size() == 2 && hatches.size() == 2
                && StageMetrics.canShareBlastFeed(stage.recipe) && members.stream().allMatch(m -> m.isBlastFurnace()
                        && m.inputBuses.size() == 1 && m.inputHatches.size() == 1
                        && m.inputBuses.contains(buses.get(0)) == m.inputHatches.contains(hatches.get(0)));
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

    /** One physical hatch can finish the whole shared-bus order without leaving any excess. */
    public boolean finishesSharedFeed(ItemKey key, int quota, int transfer, int outstanding) {
        return quota > 0 && transfer > quota && transfer == outstanding && sharedReturnMb == 0
                && shareableExtra(key, quota, transfer) == transfer - quota;
    }

    /** 共用同一条固体总线时，每台高炉实际完成的批次数可以不同，按整组核对多倒量。 */
    public int sharedReturnMb() { return sharedReturnMb; }
    public int sharedBatchMb() { return fluidPerBatch; }
    public String sharedFluid() { return sharedFeedFluid == null ? null : sharedFeedFluid.getFluidName(); }
    public int settledAt(BlockPos3 hatch) { return sharedSettled.getOrDefault(hatch, 0); }

    public boolean canReturn(BlockPos3 hatch, int poured, int live) {
        int unclaimed = poured - settledAt(hatch);
        return fluidPerBatch > 0 && hatches.contains(hatch) && live >= 0 && live <= sharedReturnMb
                && live <= unclaimed && (unclaimed - live) % fluidPerBatch == 0;
    }

    public void received(BlockPos3 hatch, int amount) {
        settleReturn(hatch, amount, 0);
    }

    /** 取回和机器新消耗的液体都会减少待退量，只有前者算作实收。 */
    public void settleReturn(BlockPos3 hatch, int received, int consumed) {
        int amount = Math.addExact(received, consumed);
        if (!hatches.contains(hatch) || amount <= 0 || amount > sharedReturnMb)
            throw new IllegalArgumentException("Unexpected shared return");
        sharedReturnMb -= amount;
        sharedSettled.merge(hatch, amount, Math::addExact);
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

    public String otherHatchNeeds(BlockPos3 current, ItemKey fluid) {
        for (var hatch : hatches) {
            if (hatch.equals(current)) continue;
            int amount = limit(hatch, fluid, Integer.MAX_VALUE);
            if (amount > 0) return "，另一进料口 @" + hatch + " 还需 " + amount + " L";
        }
        return "";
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
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("总线或仓室实收超过本批配额 @" + port);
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
