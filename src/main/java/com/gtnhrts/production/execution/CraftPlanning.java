package com.gtnhrts.production.execution;

import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PlanStock;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.QueuePlanCache;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** 仅在客户端线程采集快照和接收结果。后台不读取背包、世界、队列或投影管理器。 */
final class CraftPlanning {
    private CraftPlanning() {}

    // 可用性仍按实时位置筛选，排序固定用下单时的位置，走动不能让同一批机器反复作废规划。
    static void sortStations(List<WorldStation> stations, BlockPos3 origin) {
        stations.sort(java.util.Comparator
                .comparingDouble((WorldStation s) -> WorldStation.effectiveStorageDistSq(s.pos, origin))
                .thenComparingInt(s -> s.pos.x).thenComparingInt(s -> s.pos.y).thenComparingInt(s -> s.pos.z));
    }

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
        if (ItemKey.sameObservedStock(before, now)) return false;
        if (plan == null || (plan.success && plan.stages.isEmpty())) return true;
        var demand = new PlanStock(List.of(plan), cell);
        return demand.hasNewSource(before, now) || !demand.same(before, now);
    }

    static CompletableFuture<List<QueueWorkPlan.Work>> submitQueue(long serial, List<QueueWorkPlan.Order> orders,
                        Map<ItemKey, Integer> stock, List<WorldStation> stations, ItemKey cell, BlockPos3 feet,
                        List<?> context) {
        var result = new CompletableFuture<List<QueueWorkPlan.Work>>();
        boolean submitted = ClientWarmupManager.runWorldAsync("production-plan:" + serial, () -> {
            try {
                var plans = QueueWorkPlan.plan(orders, stock, (order, available) -> {
                    if (result.isCancelled()) throw new java.util.concurrent.CancellationException();
                    var key = QueuePlanCache.orderKey(context, order.target(), order.count(), order.pins(), available);
                    var cached = QueuePlanCache.get(key);
                    if (cached != null) return cached;
                    var plan = ProductionPlanner.planWithPreview(order.target(), order.count(), true, available,
                            stations, InGameRecipeSource.get(), order.pins(), cell, feet, null, result::isCancelled);
                    if (!result.isCancelled()) QueuePlanCache.remember(key, plan);
                    return plan;
                });
                result.complete(plans);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        });
        if (!submitted) result.completeExceptionally(new IllegalStateException("Planner worker unavailable"));
        return result;
    }

    static CompletableFuture<Integer> capacity(long serial, ProductionPlan failed, List<WorldStation> stations,
            Map<String, String> pins, ItemKey cell, BlockPos3 feet, Map<ItemKey, Integer> recovered) {
        var result = new CompletableFuture<Integer>();
        if (!ClientWarmupManager.runWorldAsync("capacity:" + serial, () -> {
            try {
                result.complete(ProductionPlanner.smallerOrder(failed, stations, InGameRecipeSource.get(), pins,
                        cell, feet, recovered, result::isCancelled));
            } catch (RuntimeException | LinkageError unavailable) {
                result.completeExceptionally(unavailable);
            }
        })) result.cancel(false);
        return result;
    }

    static boolean staleQueue(List<QueueWorkPlan.Work> plans, Map<ItemKey, Integer> before,
                              Map<ItemKey, Integer> after, ItemKey cell) {
        if (ItemKey.sameObservedStock(before, after)) return false;
        var needed = new PlanStock(plans.stream().map(QueueWorkPlan.Work::original).toList(), cell);
        return needed.hasNewSource(before, after) || !needed.same(before, after);
    }

    static CompletableFuture<ProductionPlan> submit(long serial, ItemKey target, int quantity, boolean projection,
                                                    Map<ItemKey, Integer> stock, List<WorldStation> stations,
                                                    Map<String, String> pins, ItemKey cell, BlockPos3 feet,
                                                    List<?> context, Map<ItemKey, Integer> recovered) {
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
                            InGameRecipeSource.get(), pins, cell, feet, null, result::isCancelled, recovered);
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
