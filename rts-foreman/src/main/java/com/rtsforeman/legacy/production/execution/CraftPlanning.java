package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.PlanStock;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.production.recipe.QueuePlanCache;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.WorldStation;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** 仅在客户端线程采集快照和接收结果。后台不读取背包、世界、队列或投影管理器。 */
final class CraftPlanning {
    private CraftPlanning() {}

    static int projectionBatch(int queued, int cap, boolean canFetchOrPlace) {
        return canFetchOrPlace ? 0 : Math.max(0, Math.min(queued, cap));
    }

    static boolean stale(int requested, int live, Map<ItemKey, Integer> before, Map<ItemKey, Integer> now,
                         Map<String, String> pins, Map<String, String> currentPins) {
        return stale(requested, live, before, now, pins, currentPins, null, null);
    }

    // 只核实这次正式求解的结果。预览树和缓存的完整键仍不能代替开工检查。
    static boolean stale(int requested, int live, Map<ItemKey, Integer> before, Map<ItemKey, Integer> now,
                         Map<String, String> pins, Map<String, String> currentPins, ProductionPlan plan, ItemKey cell) {
        if (requested != live || !pins.equals(currentPins)) return true;
        if (before.equals(now)) return false;
        if (plan == null || (plan.success && plan.stages.isEmpty())) return true;
        return !new PlanStock(List.of(plan), cell).same(before, now);
    }

    static CompletableFuture<ProductionPlan> submit(long serial, ItemKey target, int quantity, boolean projection,
                                                    Map<ItemKey, Integer> stock, List<WorldStation> stations,
                                                    Map<String, String> pins, ItemKey cell, BlockPos3 feet,
                                                    List<?> context) {
        CompletableFuture<ProductionPlan> result = new CompletableFuture<>();
        List<?> key = QueuePlanCache.orderKey(context, target, quantity, pins, stock);
        ProductionPlan cached = QueuePlanCache.get(key);
        if (cached != null) {
            result.complete(cached);
            return result;
        }
        boolean submitted = ClientWarmupManager.runWorldAsync("production-plan:" + serial, () -> {
            try {
                int count = quantity;
                while (!result.isCancelled()) {
                    ProductionPlan plan = ProductionPlanner.planWithPreview(target, count, true, stock, stations,
                            InGameRecipeSource.get(), pins, cell, feet, null, result::isCancelled);
                    if (plan.success || !projection || count == 1) {
                        // 折半后的投影计划不能缓存到原数量的键上。
                        if (result.complete(plan) && count == quantity) QueuePlanCache.remember(key, plan);
                        return;
                    }
                    count = Math.max(1, count / 2);
                }
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        });
        if (!submitted) result.completeExceptionally(new IllegalStateException("Planner worker unavailable"));
        return result;
    }
}
