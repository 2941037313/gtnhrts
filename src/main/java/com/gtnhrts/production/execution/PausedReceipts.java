package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private final List<Product> products = new ArrayList<>();
    private final Map<ItemKey, Integer> baseline = new LinkedHashMap<>();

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
            baseline.computeIfAbsent(product.item, inventory::applyAsInt);
            baseline.merge(product.item, -product.received(), Integer::sum);
        }
    }

    void excludePriorPickup(ActiveMachineRun run, ItemKey item, int amount, int bag, boolean prior) {
        Integer start = baseline.get(item);
        if (start == null) return;
        // The player may have completed the whole batch despite an unobserved pour.
        if (!prior && bag - start >= run.expectedHarvest()) return;
        baseline.put(item, StageSupplies.add(start, amount));
    }

    boolean observe(ToIntFunction<ItemKey> inventory, Receipt receipt) {
        if (products.isEmpty()) return false;
        var delta = new LinkedHashMap<ItemKey, Integer>();
        baseline.forEach((key, count) -> delta.put(key, inventory.applyAsInt(key) - count));
        // 同窗精确核对先执行，已经记过的收货在这里扣掉。
        for (var p : products) delta.merge(p.item, -p.received(), Integer::sum);
        boolean changed = false;
        for (var p : products) {
            int amount = Math.min(delta.get(p.item), p.goal - p.received());
            if (amount <= 0) continue;
            var run = p.run;
            if (p.primary) run.collectedOutput += amount;
            else run.receivedByproducts.merge(p.item, amount, Integer::sum);
            delta.merge(p.item, -amount, Integer::sum);
            run.reconcilePlayerOutput();
            receipt.record(run, p.item, amount);
            changed = true;
        }
        return changed;
    }

    void clear() {
        baseline.clear();
        products.clear();
    }
}
