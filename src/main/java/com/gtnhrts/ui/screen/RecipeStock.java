package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.SingleUseTools;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 在打开菜单时按一份库存快照比较各做法的直接用料，不递归规划、不改变玩家的选择。 */
final class RecipeStock {
    enum Supply { ENOUGH, PARTIAL, NONE }

    record Material(IngredientSpec spec, ItemKey key, int available, int needed) {
        boolean enough() { return available >= needed; }
        String quantity() {
            return TerminalCatalog.compact(available) + "/" + TerminalCatalog.compact(needed)
                    + (key != null && key.isFluid() ? "L" : "");
        }
    }

    record Bill(List<Material> inputs, int batches, Supply supply) {
        /** 按满足当前需求的完整批数累计，借用的模具、工具和编程电路不消耗。 */
        long consumption() {
            long total = 0;
            for (var item : inputs) if (!item.spec.nonConsumed) total += item.needed;
            return total;
        }

        // 同一个工作台图标下的两种工具做法，不能只让缺货的一次性工具有图标。
        Material tool() {
            Material reusable = null;
            for (var input : inputs) {
                if (SingleUseTools.isSingleUse(input.key)) return input;
                if (reusable == null && GtCraftTools.roleOf(input.spec) != null) reusable = input;
            }
            return reusable;
        }

        /** 优先展示缺少的消耗品，模具、电路不能挤掉要找的矿石或流体。 */
        Material preview() {
            Material fallback = null;
            for (var item : inputs) {
                if (!item.spec.nonConsumed && !item.enough()) return item;
                if (fallback == null || fallback.spec.nonConsumed && !item.spec.nonConsumed) fallback = item;
            }
            return fallback;
        }
    }

    private final Map<ItemKey, Integer> stock;
    private final Map<String, List<ItemKey>> byId = new HashMap<>();

    RecipeStock(Map<ItemKey, Integer> stock) {
        this.stock = stock;
        for (var item : stock.keySet()) {
            byId.computeIfAbsent(item.registryId, id -> new ArrayList<>()).add(item);
            int suffix = item.registryId.indexOf("#tic=");
            if (suffix > 0) byId.computeIfAbsent(item.registryId.substring(0, suffix), id -> new ArrayList<>()).add(item);
        }
    }

    static int count(Map<ItemKey, Integer> stock, ItemKey item) {
        if (item == null) return 0;
        if (item.meta != ItemKey.WILDCARD_META) return stock.getOrDefault(item, 0);
        long total = 0;
        for (var entry : stock.entrySet()) {
            if (entry.getKey().matches(item)) total += entry.getValue();
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    static int demand(RecipeTreeNode node, boolean root) {
        // 成品订单是新增数量。中间材料只需补差，已齐的分支仅预览单次做法。
        return root ? node.requiredCount : Math.max(0, node.requiredCount - node.fromStockCount - node.fromEarlierStages);
    }

    Bill bill(RecipeStep recipe, int demand) {
        int runs = 1 + (Math.max(1, demand) - 1) / Math.max(1, recipe.primaryOutputCount);
        int batches = demand <= 0 ? 1 : ProductionPlanner.ChancedRecipePriorityPolicy
                .computeInitialChancedBatches(runs, recipe.outputChance);
        var slots = new ArrayList<Integer>();
        for (int index = 0; index < recipe.inputs.size(); index++) {
            var input = recipe.inputs.get(index);
            if (input != null && !input.isProgrammedCircuit) slots.add(index);
        }
        slots.sort(Comparator.comparingInt(index -> recipe.inputs.get(index).allocationPriority()));
        Map<ItemKey, Integer> used = new HashMap<>();
        Material[] bill = new Material[recipe.inputs.size()];
        boolean complete = true, any = false;
        for (int index : slots) {
            var input = recipe.inputs.get(index);
            int need = input.nonConsumed ? Math.max(1, input.count) : multiply(input.count, batches);
            var keys = new LinkedHashSet<ItemKey>();
            for (var alt : input.stockAlternatives(stock.keySet())) {
                if (alt == null) continue;
                if (alt.meta != ItemKey.WILDCARD_META && alt.meta != 0) {
                    if (stock.containsKey(alt)) keys.add(alt);
                    continue;
                }
                for (var candidate : byId.getOrDefault(alt.registryId, List.of())) {
                    if (candidate.matches(alt)) keys.add(candidate);
                }
            }
            ItemKey preferred = input.displayAlternative();
            ItemKey shown = preferred;
            int available = 0, largest = 0, remaining = need;
            var ordered = new ArrayList<>(keys);
            ordered.sort(Comparator.comparingInt((ItemKey key) -> stock.get(key) - used.getOrDefault(key, 0))
                    .reversed().thenComparing(key -> !key.equals(preferred)));
            for (var key : ordered) {
                int count = stock.get(key) - used.getOrDefault(key, 0);
                if (count <= 0) continue;
                if (count > largest || count == largest && key.equals(preferred)) {
                    shown = key;
                    largest = count;
                }
                available = (int) Math.min(Integer.MAX_VALUE, (long) available + count);
                if (remaining > 0) {
                    int take = Math.min(count, remaining);
                    used.merge(key, take, Integer::sum);
                    remaining -= take;
                }
            }
            complete &= remaining == 0;
            any |= available > 0;
            bill[index] = new Material(input, shown, available, need);
        }
        List<Material> ordered = new ArrayList<>(slots.size());
        for (var input : bill) if (input != null) ordered.add(input);
        return new Bill(List.copyOf(ordered), batches, complete ? Supply.ENOUGH : any ? Supply.PARTIAL : Supply.NONE);
    }

    static int multiply(int count, int batches) {
        return (int) Math.min(Integer.MAX_VALUE, (long) count * batches);
    }
}
