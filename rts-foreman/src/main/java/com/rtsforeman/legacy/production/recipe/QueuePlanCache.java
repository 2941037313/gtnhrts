package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.WorldStation;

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
        return Arrays.asList(session, recipes, lines, language, feet, cell, machines, QuestRecipeHints.current(), ProductionQueue.get().disabledRecipes());
    }

    public static List<?> orderKey(List<?> context, ItemKey target, int count,
                                   Map<String, String> pins, Map<ItemKey, Integer> remaining) {
        return Arrays.asList(context, target, count, new LinkedHashMap<>(pins), new LinkedHashMap<>(remaining));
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
