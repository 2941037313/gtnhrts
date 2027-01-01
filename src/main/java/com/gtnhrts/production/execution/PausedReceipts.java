package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** 暂停时记下背包和本单收货量。跨窗口只认净增，同一份增量只能分给一道工序。 */
final class PausedReceipts {
    private record Product(ActiveMachineRun run, ItemKey item, boolean primary, int goal) {
        int received() {
            return primary ? run.collectedOutput : run.receivedByproducts.getOrDefault(item, 0);
        }
    }

    @FunctionalInterface
    interface Receipt {
        void record(ActiveMachineRun run, ItemKey item, int amount);
    }

    private final Predicate<ItemKey> awaiting;

    PausedReceipts() { this(key -> false); }
    PausedReceipts(Predicate<ItemKey> awaiting) { this.awaiting = awaiting; }

    private final List<Product> products = new ArrayList<>();
    private record Baseline(long bag, long journal, long credited, long seen) {}
    private final Map<ItemKey, Baseline> baseline = new LinkedHashMap<>();
    private record Planned(int bag, long journal) {}
    private int addition(ItemKey key, Planned before, int held) {
        if (awaiting.test(key)) return 0;
        var start = baseline.get(key);
        long counted = 0;
        if (start != null) {
            // 同一产物可能已开工一批，后面还有几批。先扣掉已认领的收货和开工前的旧货。
            for (var p : products) if (p.item.equals(key)) counted += p.received();
            counted -= start.credited;
        }
        long gain = (long) held - (start == null ? before.bag : start.bag);
        return (int) TransferBalance.unrecorded(gain, ItemMovements.receivedTotal(key) - before.journal, counted);
    }
    private final Map<ItemKey, Planned> planned = new LinkedHashMap<>();
    private final java.util.Set<ItemKey> unsettled = new java.util.LinkedHashSet<>();
    private final Map<ItemKey, Long> forwarded = new LinkedHashMap<>();

    void exclude(ItemKey item) {
        if (item == null) return;
        unsettled.add(item);
        planned.keySet().removeIf(key -> item.matches(key) || key.matches(item));
        products.removeIf(p -> item.matches(p.item) || p.item.matches(item));
        baseline.keySet().removeIf(key -> item.matches(key) || key.matches(item));
    }

    // 只抵扣已确认投给下游的物料。整理背包、存入箱子再取回不能生成新的入包记录。
    void forwarded(ItemKey key, int amount) {
        if (amount > 0 && baseline.containsKey(key)) forwarded.merge(key, (long) amount, Long::sum);
    }

    // 只用暂停后仍在包中的净增量。其他订单已有记录的收货不能再当作玩家补齐。
    void watchPlanned(ItemKey key, ToIntFunction<ItemKey> inventory) {
        if (!key.isSmelteryFluid()
                && unsettled.stream().noneMatch(item -> item.matches(key) || key.matches(item)))
            planned.computeIfAbsent(key, k -> new Planned(inventory.applyAsInt(k), ItemMovements.receivedTotal(k)));
    }

    ItemKey supplied(ToIntFunction<ItemKey> inventory) {
        for (var entry : planned.entrySet())
            if (addition(entry.getKey(), entry.getValue(), inventory.applyAsInt(entry.getKey())) > 0) return entry.getKey();
        return null;
    }

    Map<ItemKey, Integer> additions(ToIntFunction<ItemKey> inventory, Map<ItemKey, Integer> priority) {
        return additions(inventory, priority, planned.keySet());
    }

    Map<ItemKey, Integer> additions(ToIntFunction<ItemKey> inventory, Map<ItemKey, Integer> priority,
                                    java.util.Set<ItemKey> requested) {
        var result = new LinkedHashMap<ItemKey, Integer>();
        for (var key : requested) {
            var before = planned.get(key);
            if (before == null) continue;
            int held = inventory.applyAsInt(key);
            int amount = Math.min(addition(key, before, held), held - StorageCapacity.countMatching(priority, key));
            if (amount > 0) result.put(key, amount);
        }
        return result;
    }

    boolean watchingRuns() { return !products.isEmpty(); }

    void begin(Collection<ActiveMachineRun> runs, ToIntFunction<ItemKey> inventory) {
        clear();
        for (var run : runs) {
            if (run.boundLine != null || run.assignedStation == null || run.checkingOldOutputs
                    || run.interruptedTransfer != null || run.outputDrainReceipt != null) continue;
            var item = run.stage.recipe.primaryOutput;
            if (!item.isSmelteryFluid()) products.add(new Product(run, item, true, run.expectedHarvest()));
        }
        // 同名物品优先满足主产物，再核对副产物。
        for (var main : List.copyOf(products)) {
            main.run.expectedSolidByproducts().forEach((key, goal) ->
                    products.add(new Product(main.run, key, false, goal)));
        }
        for (var product : products) {
            var start = baseline.computeIfAbsent(product.item, key ->
                    new Baseline(inventory.applyAsInt(key), ItemMovements.receivedTotal(key), 0, 0));
            baseline.put(product.item, new Baseline(start.bag, start.journal, start.credited + product.received(), 0));
        }
    }

    void excludePriorPickup(ActiveMachineRun run, ItemKey item, int amount, int bag, boolean prior) {
        var start = baseline.get(item);
        if (start == null) return;
        // The player may have completed the whole batch despite an unobserved pour.
        if (!prior && (long) bag - start.bag + start.credited >= run.expectedHarvest()) return;
        baseline.put(item, new Baseline(start.bag + amount, start.journal, start.credited, Math.max(0, start.seen - amount)));
    }

    boolean observe(ToIntFunction<ItemKey> inventory, Receipt receipt) {
        if (products.isEmpty()) return false;
        var delta = new LinkedHashMap<ItemKey, Long>();
        // 手动收取可能已写入工序和物品日志。其他订单的入包只有日志，不能记成本单产出。
        for (var p : products) delta.merge(p.item, (long) p.received(), Long::sum);
        baseline.replaceAll((key, start) -> {
            if (awaiting.test(key)) {
                delta.put(key, 0L);
                return start;
            }
            long gain = inventory.applyAsInt(key) + forwarded.getOrDefault(key, 0L) - start.bag;
            long counted = Math.max(start.seen, delta.get(key) - start.credited);
            delta.put(key, TransferBalance.unrecorded(gain, ItemMovements.receivedTotal(key) - start.journal, counted));
            // 背包先变化、机器随后确认的是同一笔。二者取大，不能各扣一次，也不因遥测过期重算。
            return gain <= start.seen ? start : new Baseline(start.bag, start.journal, start.credited, gain);
        });
        boolean changed = false;
        long now = System.currentTimeMillis();
        for (var p : products) {
            var run = p.run;
            int pending = p.primary ? run.pendingDuringPause(now) : 0;
            int goal = p.primary ? p.goal : run.expectedSolidByproducts().getOrDefault(p.item, 0);
            int amount = (int) Math.min(delta.get(p.item), (long) goal - p.received() - pending);
            if (amount <= 0) continue;
            if (p.primary) run.creditPlayerSupply(amount, pending);
            else {
                run.receivedByproducts.merge(p.item, amount, Integer::sum);
                run.reconcilePlayerOutput();
            }
            delta.merge(p.item, -(long) amount, Long::sum);
            receipt.record(run, p.item, amount);
            changed = true;
        }
        return changed;
    }

    void clear() {
        baseline.clear();
        products.clear();
        planned.clear();
        unsettled.clear();
        forwarded.clear();
    }
}
