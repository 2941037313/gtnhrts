package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;

/** “重新做”隔离开工前的库存。重排只放行本单已产出的背包增量和已核销的产线交付。 */
record OrderIntermediates(Map<ItemKey, Balance> items) {
    private static final String PREFIX = "intermediate.";
    static final OrderIntermediates EMPTY = new OrderIntermediates(Map.of());

    record Balance(int opening, int collected, int delivered) {
        Balance(int opening, int collected) { this(opening, collected, 0); }

        int available(int held) {
            return add(Math.min(collected, Math.max(0, held - opening)), delivered);
        }
    }

    OrderIntermediates {
        items = Map.copyOf(items);
    }

    static OrderIntermediates begin(ItemKey target, Map<String, String> pins, ToIntFunction<ItemKey> inBag) {
        var items = new LinkedHashMap<ItemKey, Balance>();
        for (var item : ProductionQueue.kitTargets(pins).keySet())
            items.put(item, new Balance(inBag.applyAsInt(item), 0));
        for (var item : ProductionQueue.freshInputs(pins)) {
            if (!item.matches(target) && !item.isSmelteryFluid() && item.meta != ItemKey.WILDCARD_META)
                items.put(item, new Balance(inBag.applyAsInt(item), 0));
        }
        return items.isEmpty() ? EMPTY : new OrderIntermediates(items);
    }

    // 基于本次开工时的快照重算，同一次运行反复存档不会累加同一笔产量。
    OrderIntermediates checkpoint(ProductionPlan plan, IntPredicate done, List<ActiveMachineRun> runs,
                                  ToIntFunction<ItemKey> inBag) {
        return checkpoint(plan, done, runs, inBag, null, 0);
    }

    OrderIntermediates checkpoint(ProductionPlan plan, IntPredicate done, List<ActiveMachineRun> runs,
                                  ToIntFunction<ItemKey> inBag, ItemKey partial, int count) {
        return checkpoint(plan, done, runs, inBag, partial, count, Map.of());
    }

    OrderIntermediates checkpoint(ProductionPlan plan, IntPredicate done, List<ActiveMachineRun> runs,
                                  ToIntFunction<ItemKey> inBag, ItemKey partial, int count, Map<ItemKey, Integer> extras) {
        if (items.isEmpty()) return this;
        var produced = new LinkedHashMap<>(extras);
        if (partial != null && items.containsKey(partial)) produced.merge(partial, count, OrderIntermediates::add);
        for (var stage : plan.stages) {
            if (items.containsKey(stage.recipe.primaryOutput) && done.test(stage.stageIndex))
                produced.merge(stage.recipe.primaryOutput, stage.expectedOutputCount, OrderIntermediates::add);
        }
        for (var run : runs) {
            if (run == null || run.checkingOldOutputs || done.test(run.stage.stageIndex)) continue;
            var recipe = run.stage.recipe;
            if (run.collectedOutput > 0 && items.containsKey(recipe.primaryOutput))
                produced.merge(recipe.primaryOutput, run.collectedOutput, OrderIntermediates::add);
            for (var extra : recipe.extraOutputs) {
                if (extra.item.equals(recipe.primaryOutput) || !items.containsKey(extra.item)) continue;
                var actual = run.collectsExtra(extra.item) ? run.lineExtras : run.receivedByproducts;
                produced.merge(extra.item, actual.getOrDefault(extra.item, 0), OrderIntermediates::add);
            }
        }
        // 卸载可以发生在两次存档之间。没有背包可查时只带走已实收的工作台批次。
        var balances = inBag == null ? unverifiedBag(partial, count) : received(produced, inBag);
        if (plan.rootTree == null || !plan.rootTree.isKitRoot()) return balances;
        // A finished part may already be deposited in storage. A production receipt survives that
        // transfer. A part also consumed by another stage must still pass the physical balance check.
        var next = new LinkedHashMap<>(balances.items);
        plan.products.forEach((item, required) -> {
            var old = items.get(item);
            if (old == null || plan.stages.stream().anyMatch(s -> s.consumedInputs.containsKey(item))) return;
            int delivered = add(old.delivered, produced.getOrDefault(item, 0));
            next.put(item, new Balance(old.opening, 0, Math.min(delivered, required)));
        });
        return new OrderIntermediates(next);
    }

    private OrderIntermediates unverifiedBag(ItemKey partial, int count) {
        var next = new LinkedHashMap<ItemKey, Balance>();
        items.forEach((item, old) -> next.put(item, new Balance(old.opening,
                item.equals(partial) ? add(old.collected, count) : 0)));
        return new OrderIntermediates(next);
    }

    OrderIntermediates preserveCollected(OrderIntermediates previous) {
        if (items.isEmpty()) return this;
        var next = new LinkedHashMap<>(items);
        next.replaceAll((item, balance) -> {
            var old = previous.items.get(item);
            return old != null && old.opening == balance.opening && old.collected > balance.collected
                    ? new Balance(balance.opening, old.collected, balance.delivered) : balance;
        });
        return items.equals(next) ? this : new OrderIntermediates(next);
    }

    OrderIntermediates received(Map<ItemKey, Integer> produced, ToIntFunction<ItemKey> inBag) {
        if (items.isEmpty()) return this;
        var next = new LinkedHashMap<ItemKey, Balance>();
        items.forEach((item, old) -> {
            int held = inBag.applyAsInt(item);
            int quantity = add(add(old.collected, old.delivered), produced.getOrDefault(item, 0));
            next.put(item, new Balance(old.opening, Math.min(quantity, Math.max(0, held - old.opening))));
        });
        return items.equals(next) ? this : new OrderIntermediates(next);
    }

    // Only the next plan may use a confirmed line receipt outside the bag. The planner
    // still caps this allowance by real accessible stock, and a checkpoint retires it.
    OrderIntermediates delivered(List<JobRecoveryManager.Delivery> deliveries) {
        if (items.isEmpty()) return this;
        var next = new LinkedHashMap<>(items);
        for (var delivery : deliveries) {
            next.computeIfPresent(delivery.item(), (item, old) ->
                    new Balance(old.opening, old.collected, add(old.delivered, delivery.quantity())));
        }
        return items.equals(next) ? this : new OrderIntermediates(next);
    }

    Map<ItemKey, Integer> available(ToIntFunction<ItemKey> inBag) {
        if (items.isEmpty()) return Map.of();
        var result = new LinkedHashMap<ItemKey, Integer>();
        items.forEach((item, balance) -> {
            int usable = balance.available(inBag.applyAsInt(item));
            if (usable > 0) result.put(item, usable);
        });
        return Map.copyOf(result);
    }

    private static int add(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + Math.max(0, b));
    }

    void write(Properties p) {
        items.forEach((key, value) -> {
            p.setProperty(PREFIX + key.canonicalKey(), value.opening + "," + value.collected);
            if (value.delivered > 0) p.setProperty("delivered." + key.canonicalKey(), Integer.toString(value.delivered));
        });
    }

    static OrderIntermediates read(Properties p) {
        var items = new LinkedHashMap<ItemKey, Balance>();
        for (String key : p.stringPropertyNames()) {
            if (!key.startsWith(PREFIX)) continue;
            var item = ItemKey.fromCanonicalKey(key.substring(PREFIX.length()));
            var pair = p.getProperty(key).split(",", 2);
            if (item == null || pair.length != 2) continue;
            int opening = Integer.parseInt(pair[0]);
            int collected = Integer.parseInt(pair[1]);
            int delivered = Integer.parseInt(p.getProperty("delivered." + item.canonicalKey(), "0"));
            if (opening >= 0 && collected >= 0 && delivered >= 0) items.put(item, new Balance(opening, collected, delivered));
        }
        return items.isEmpty() ? EMPTY : new OrderIntermediates(items);
    }
}
