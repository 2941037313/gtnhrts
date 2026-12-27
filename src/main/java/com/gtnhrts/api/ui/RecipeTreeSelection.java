package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.ProductionQueue;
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
