package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;

/** Pure operation-lock table. Codes are frozen C05 RTS-EXEC values, never inferred from text. */
public final class QueueLockPolicy {

    public static final String LOCKED = "RTS-EXEC-026";
    public static final String ILLEGAL = "RTS-EXEC-030";

    public enum Operation { SET_COUNT, REMOVE, START }

    public record Decision(boolean allowed, String code, String reason) {
    }

    private static final Decision ALLOW = new Decision(true, null, null);

    private QueueLockPolicy() {
    }

    public static Decision check(ProductionQueue queue, String entryId, Operation operation,
            int newCount) {
        QueueEntry target = ProductionQueueModel.entry(queue, entryId);
        if (target == null) {
            return deny(ILLEGAL, "entry_not_found");
        }
        QueueEntryState state = target.state();
        if (operation == Operation.REMOVE) {
            return ProductionQueueModel.isActive(state) ? deny(LOCKED, "queue_entry_locked") : ALLOW;
        }
        if (operation == Operation.SET_COUNT) {
            if (ProductionQueueModel.isActive(state)) {
                return deny(LOCKED, "queue_entry_locked");
            }
            if (ProductionQueueModel.isTerminal(state)) {
                return deny(ILLEGAL, "terminal_entry");
            }
            if (newCount <= 0) {
                return deny(ILLEGAL, "count_not_positive");
            }
            if (state == QueueEntryState.WAITING_MANUAL && newCount <= target.confirmedDone()) {
                return deny(ILLEGAL, "count_not_above_confirmed");
            }
            return ALLOW;
        }
        // START
        if (ProductionQueueModel.isTerminal(state)) {
            return deny(ILLEGAL, "terminal_entry");
        }
        for (QueueEntry entry : queue.entries()) {
            if (ProductionQueueModel.isActive(entry.state())) {
                return deny(LOCKED, entry.entryId().equals(entryId)
                        ? "queue_entry_locked" : "another_entry_active");
            }
        }
        if (state != QueueEntryState.QUEUED && state != QueueEntryState.WAITING_MANUAL) {
            return deny(ILLEGAL, "start_state_illegal");
        }
        return ALLOW;
    }

    public static Decision deny(String code, String reason) {
        return new Decision(false, code, reason);
    }
}
