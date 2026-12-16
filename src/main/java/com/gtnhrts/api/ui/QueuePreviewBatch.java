package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.DisabledRecipes;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    ProductionPlan snapshotFor(QueueEntry row) {
        int i = rows.indexOf(row);
        return i < 0 || snapshot == null ? null : snapshot.get(i);
    }
}
