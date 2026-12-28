package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.StorageAccessConfig;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/** An editable draft never selects, reserves, or persists a queue entry. */
final class PatternTreeDraft {
    record Environment(int access, long lines, long recipes, boolean scanning) {
        static Environment current() {
            return new Environment(StorageAccessConfig.get().getRevision(), ProductionLineStore.get().getRevision(),
                    InGameRecipeSource.get().getIndexRevision(), ClientWarmupManager.get().isStationScanPending());
        }
    }

    private final Supplier<Environment> environment;
    private Environment captured;
    private final Supplier<Map<ItemKey, Integer>> stock;
    private int untilCheck;
    private final PreviewStock stockCheck = new PreviewStock();
    private ProductionPlan refreshing;
    private final ProductionQueue queue;
    private final Function<QueueEntry, CompletableFuture<ProductionPlan>> preview;
    private QueueEntry entry;
    private CompletableFuture<ProductionPlan> work;
    private long revision;

    PatternTreeDraft() {
        this(ProductionQueue.get(), row -> CraftingUiApi.get().previewTerminalOrder(row), Environment::current,
                () -> CraftingUiApi.get().getAvailableStockMap());
    }

    PatternTreeDraft(ProductionQueue queue, Function<QueueEntry, CompletableFuture<ProductionPlan>> preview) {
        this(queue, preview, () -> new Environment(0, 0, 0, false));
    }

    PatternTreeDraft(ProductionQueue queue, Function<QueueEntry, CompletableFuture<ProductionPlan>> preview,
                     Supplier<Environment> environment) {
        this(queue, preview, environment, null);
    }

    PatternTreeDraft(ProductionQueue queue, Function<QueueEntry, CompletableFuture<ProductionPlan>> preview,
                     Supplier<Environment> environment, Supplier<Map<ItemKey, Integer>> stock) {
        this.stock = stock;
        this.environment = environment;
        this.queue = queue;
        this.preview = preview;
    }

    void open(QueueEntry row) {
        if (row == null || row.target == null || queue.findByEntryId(row.entryId) != null) return;
        entry = row;
        refresh();
    }

    QueueEntry entry() { return entry; }

    void count(int count) {
        if (entry == null || entry.getCount() == count) return;
        var previous = displayPlan();
        entry.setCount(count);
        refresh(previous);
    }

    void refresh() { refresh(null); }

    private void refresh(ProductionPlan previous) {
        if (entry == null) return;
        suspend();
        refreshing = previous;
        untilCheck = 20;
        revision = queue.manualPinsRevision();
        captured = environment.get();
        if (!captured.scanning()) {
            if (stock != null) stockCheck.capture(stock.get());
            work = preview.apply(entry);
        }
    }

    private boolean stale() {
        return revision != queue.manualPinsRevision() || !environment.get().equals(captured);
    }

    void tick() {
        if (entry == null) return;
        if (stale() || work == null && !captured.scanning()) {
            // Scanning can span multiple ticks. Retain the tree while the station index catches up.
            refresh(revision == queue.manualPinsRevision() ? displayPlan() : null);
        }
        // ME 同步可能晚于首次预览。仅在库存确实变化时重算，保留本单数量、手选和现货限制。
        else if (stock != null && --untilCheck <= 0) {
            untilCheck = 20;
            ProductionPlan shown = plan();
            if (shown == null) return;
            var latest = stock.get();
            if (stockCheck.changed(shown, latest)) {
                // Do not tear down the tree, quantity field and timing row for a passive inventory update.
                refreshing = shown;
                stockCheck.capture(latest);
                work = preview.apply(entry);
            }
        }
    }

    boolean pending() {
        return entry != null && (work == null || !work.isDone() || stale());
    }

    ProductionPlan displayPlan() {
        if (entry == null || revision != queue.manualPinsRevision()) return null;
        var latest = currentResult();
        if (latest != null && (latest.rootTree != null || refreshing == null)) return latest;
        // 换数量时只保留同一草稿的旧图，让输入框和缩放不随后台任务消失。
        return refreshing != null && entry.target.equals(refreshing.target) ? refreshing : null;
    }

    private ProductionPlan currentResult() {
        if (entry == null || work == null || !work.isDone() || work.isCompletedExceptionally()) return null;
        var plan = work.getNow(null);
        return plan != null && plan.targetCount == entry.getCount() && entry.target.equals(plan.target) ? plan : null;
    }

    ProductionPlan plan() { return pending() ? null : currentResult(); }

    // 库存或设备更新只替换试算结果。选方只需要这单里仍有该材料，真正开工仍要求最新的成功计划。
    boolean acceptsChoice(QueueEntry order, ProductionPlan opened, ItemKey item) {
        if (entry != order || entry == null || opened == null || item == null
                || !entry.target.equals(opened.target) || entry.getCount() != opened.targetCount) return false;
        var shown = displayPlan();
        return shown != null && (shown == opened || entry.target.equals(item) || contains(shown.rootTree, item));
    }

    private static boolean contains(RecipeTreeNode node, ItemKey item) {
        if (node == null) return false;
        if (item.equals(node.item)) return true;
        for (var child : node.children) if (contains(child, item)) return true;
        return false;
    }

    int confirm(boolean start) {
        ProductionPlan plan = plan();
        if (plan == null || start && !plan.success) return -1;
        int index = queue.enqueueDraft(entry);
        if (index >= 0) clear();
        return index;
    }

    // NEI may return to the same screen. Retain the user's choices, never an old stock snapshot.
    void suspend() {
        if (work != null) work.cancel(false);
        work = null;
        refreshing = null;
        stockCheck.clear();
    }

    void clear() {
        suspend();
        entry = null;
    }
}
