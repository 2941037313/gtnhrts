package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.production.recipe.DisabledRecipes;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.PlanStock;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.production.recipe.ProductionQueue.QueueEntry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 每笔订单都依赖排在前面的库存预留，不能只用目标物品或行号判断树是否仍属当前订单。 */
final class QueuePreviewBatch {
    final List<QueueEntry> rows;
    final QueueEntry diagnostic;
    final List<ItemKey> targets = new ArrayList<>();
    final List<Integer> counts = new ArrayList<>();
    final List<Map<String, String>> pins = new ArrayList<>();
    final List<ProductionPlan> original = new ArrayList<>();
    private final List<QueueEntry> queued;
    private final DisabledRecipes disabled;
    private List<ProductionPlan> snapshot;
    private List<ProductionPlan> published;
    private List<?> context;
    private PlanStock demand;
    private Map<ItemKey, Integer> plannedStock;
    private Map<ItemKey, Integer> lastChange;

    enum Result { CURRENT, SNAPSHOT, ORDER_CHANGED, SUPERSEDED }

    QueuePreviewBatch(ProductionQueue queue) {
        disabled = queue.disabledRecipes();
        queued = List.copyOf(queue.getEntries());
        rows = new ArrayList<>(queued);
        diagnostic = queue.getLastDiagnosticEntry();
        if (diagnostic != null && !rows.contains(diagnostic)) rows.add(diagnostic);
        for (QueueEntry row : rows) {
            targets.add(row.target);
            counts.add(row.getCount());
            pins.add(new LinkedHashMap<>(queue.getEffectivePinnedRecipes(row)));
            original.add(row.getLastPlan());
        }
    }

    boolean sameOrders(ProductionQueue queue) {
        if (disabled != queue.disabledRecipes() || !queued.equals(queue.getEntries())
                || diagnostic != queue.getLastDiagnosticEntry()) return false;
        for (int i = 0; i < rows.size(); i++) {
            QueueEntry row = rows.get(i);
            if (row.getCount() != counts.get(i) || !pins.get(i).equals(queue.getEffectivePinnedRecipes(row))) return false;
        }
        return true;
    }

    static void reserveEarlier(ProductionQueue queue, QueueEntry row, Map<ItemKey, Integer> stock,
                               Function<QueueEntry, ProductionPlan> planFor) {
        for (QueueEntry earlier : queue.getEntries()) {
            if (earlier == row) break;
            ProductionPlan plan = planFor.apply(earlier);
            if (plan != null && plan.success) ProductionQueue.deductBaseResources(stock, plan.baseResourcesUsed);
        }
    }

    boolean hasNewerPlan() {
        for (int i = 0; i < rows.size(); i++) {
            ProductionPlan current = rows.get(i).getLastPlan();
            if (current != null && current != original.get(i)) return true;
        }
        return false;
    }

    /** 只有计算时的订单、配方和库存都仍有效，结果才能写入队列或恢复失败订单。 */
    Result finish(ProductionQueue queue, List<ProductionPlan> plans, boolean inputsMatch) {
        if (hasNewerPlan()) return Result.SUPERSEDED;
        if (!sameOrders(queue)) return Result.ORDER_CHANGED;
        if (inputsMatch) return Result.CURRENT;
        snapshot = List.copyOf(plans);
        return Result.SNAPSHOT;
    }

    Result finish(ProductionQueue queue, List<ProductionPlan> plans, List<?> context, List<?> liveContext,
                  Map<ItemKey, Integer> plannedStock, Map<ItemKey, Integer> liveStock, PlanStock demand) {
        boolean sameContext = context.equals(liveContext);
        boolean sameInputs = sameContext && demand.same(plannedStock, liveStock);
        Result result = finish(queue, plans, sameInputs);
        if (result == Result.CURRENT || result == Result.SNAPSHOT) {
            this.context = context;
            this.demand = demand;
            this.plannedStock = plannedStock;
            this.published = result == Result.CURRENT ? plans : original;
            this.lastChange = sameInputs ? null : liveStock;
        }
        return result;
    }

    /**
     * 每次定时检查只核对上次算出的用料。连续补料时等两个采样点一致再重算；
     * 已经补齐或由够用变为不足时立即处理。手动重扫不走这里。
     */
    boolean skipAutomatic(ProductionQueue queue, List<?> liveContext, Map<ItemKey, Integer> liveStock) {
        if (published == null || !context.equals(liveContext) || !sameOrders(queue)) return false;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).getLastPlan() != published.get(i)) return false;
        }
        if (demand.hasNewSource(plannedStock, liveStock)) return false;
        if (demand.same(plannedStock, liveStock)) {
            lastChange = null;
            return snapshot == null; // 只读结果恢复有效时，仍需通过正常的发布流程。
        }
        if (demand.crossedThreshold(plannedStock, liveStock)
                || (lastChange != null && demand.same(lastChange, liveStock))) return false;
        lastChange = liveStock;
        return true;
    }

    ProductionPlan snapshotFor(QueueEntry row) {
        int i = rows.indexOf(row);
        return i < 0 || snapshot == null ? null : snapshot.get(i);
    }
}
