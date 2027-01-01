package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionHistory;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;

/** One explicit choice per connection. Never retain a screen, a task, a stock snapshot or its preview. */
public final class RecipeTreeSelection {
    private static volatile RecipeTreeSelection session = new RecipeTreeSelection();

    public static RecipeTreeSelection current() { return session; }

    /** Replacing the owner also isolates a late close or NEI callback from a previous world. */
    public static void newSession() { session = new RecipeTreeSelection(); }

    private String orderId;
    private QueueEntry saved;

    public void remember(QueueEntry row, boolean queued) {
        if (row == null || row.target == null) return;
        orderId = queued ? row.entryId : null;
        saved = row.isToolUpgrade() ? null : row.previewWithCount(row.getCount());
    }

    public QueueEntry liveOrder(ProductionQueue queue) {
        return orderId == null ? null : queue.findByEntryId(orderId);
    }

    public void rememberCompleted(ProductionHistory.Row row) {
        orderId = row.entryId();
        saved = null;
    }

    public ProductionHistory.Row completed(ProductionQueue queue) {
        if (orderId == null || liveOrder(queue) != null) return null;
        for (var row : queue.history().rows()) {
            if (orderId.equals(row.entryId()) && row.result() == ProductionHistory.Result.COMPLETED) return row;
        }
        return null;
    }

    /** Resolve the current ID at click time. A detached preview has no neighbours. */
    public QueueEntry neighbour(ProductionQueue queue, int direction) {
        if (orderId == null || Math.abs(direction) != 1) return null;
        int index = queue.indexOfEntryId(orderId);
        if (index < 0 || index + direction < 0 || index + direction >= queue.size()) return null;
        return queue.getEntries().get(index + direction);
    }

    /** A removed or completed order can be inspected again without reviving the order itself. */
    public QueueEntry draft(ProductionQueue queue) {
        if (saved == null || liveOrder(queue) != null) return null;
        if (orderId != null) {
            // The quantity may have changed in the queue while the player was on another page.
            for (var record : queue.history().rows()) {
                if (orderId.equals(record.entryId())) return record.draft();
            }
        }
        return saved.previewWithCount(saved.getCount());
    }
}
