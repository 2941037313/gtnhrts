package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 配方树和开始生产共用已经验证成功的整单计划。键包含轮到本单时还能用的库存。 */
public final class QueuePlanCache {
    private static final Map<List<?>, ProductionPlan> plans = new LinkedHashMap<>(32, 0.75f, true);

    private QueuePlanCache() {}

    public static List<?> context(int session, long recipes, long lines, String language,
                                  BlockPos3 feet, ItemKey cell, List<WorldStation> stations) {
        List<List<?>> machines = new ArrayList<>(stations.size());
        for (WorldStation station : stations) machines.add(station.planningProperties());
        return Arrays.asList(session, recipes, lines, language, feet, cell, machines, QuestRecipeHints.current(),
                ProductionQueue.get().disabledRecipes(), com.gtnhrts.RtsConfig.fluidCarrierOrder,
                com.gtnhrts.RtsConfig.backpacks);
    }

    public static List<?> stockKey(Map<ItemKey, Integer> stock) {
        return List.of(new LinkedHashMap<>(stock), ItemKey.observedUses(stock, key -> true),
                ItemKey.observedCells(stock, key -> true));
    }

    public static List<?> orderKey(List<?> context, ItemKey target, int count,
                                   Map<String, String> pins, Map<ItemKey, Integer> remaining) {
        return Arrays.asList(context, target, count, new LinkedHashMap<>(pins), stockKey(remaining));
    }

    public static synchronized ProductionPlan get(List<?> key) {
        return plans.get(key);
    }

    public static synchronized void forget(List<?> key) {
        plans.remove(key);
    }

    public static synchronized void remember(List<?> key, ProductionPlan plan) {
        if (!plan.success) return;
        plans.put(key, plan);
        if (plans.size() > 32) plans.remove(plans.keySet().iterator().next());
    }

    public static synchronized void clear() {
        plans.clear();
    }
}
