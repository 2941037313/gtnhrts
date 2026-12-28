package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import java.util.ArrayList;
import java.util.List;

/** Pure auto-advance rule: only after COMPLETED, never past failures or manual blockers. */
public final class QueueAutoAdvance {

    private QueueAutoAdvance() {
    }

    public static ProductionQueueModel.Outcome advanceIfIdle(ProductionQueueModel.State state) {
        ProductionQueue q = state.queue();
        if (!q.running() || q.paused()) {
            return ProductionQueueModel.unchanged(state);
        }
        for (QueueEntry entry : q.entries()) {
            if (entry.state() == QueueEntryState.PLANNING
                    || entry.state() == QueueEntryState.EXECUTING
                    || entry.state() == QueueEntryState.WAITING_MANUAL) {
                return ProductionQueueModel.unchanged(state);
            }
        }
        QueueEntry next = null;
        for (QueueEntry entry : q.entries()) {
            if (entry.state() == QueueEntryState.QUEUED
                    && (next == null || entry.orderIndex() < next.orderIndex())) {
                next = entry;
            }
        }
        if (next == null) {
            return ProductionQueueModel.unchanged(state);
        }
        int index = ProductionQueueModel.indexOf(q, next.entryId());
        QueueEntry planning = new QueueEntry(next.entryId(), next.targetKey(), next.displayKey(),
                next.count(), next.tags(), next.manualTree(), next.pins(), next.confirmedDone(),
                QueueEntryState.PLANNING, next.orderIndex());
        List<QueueEntry> entries = new ArrayList<>(q.entries());
        entries.set(index, planning);
        ProductionQueue advanced = new ProductionQueue(q.queueId(), q.scope(), next.entryId(),
                entries, q.running(), q.paused(), q.revision() + 1L);
        return ProductionQueueModel.changed(advanced, state.orderBindings(),
                ProductionQueueModel.EVENT_PLAN_START_REQUESTED);
    }
}
