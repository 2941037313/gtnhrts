package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure queue transition table. Persistence remains the caller's duty when changed=true. */
public final class QueueEntryStateMachine {

    public static final String RECOVERY = "RTS-EXEC-025";
    public static final String OUTPUT_INCOMPLETE = "RTS-EXEC-011";
    public static final String CANCEL_PARTIAL = "RTS-EXEC-027";

    private QueueEntryStateMachine() {
    }

    public static ProductionQueueModel.Outcome setCount(ProductionQueueModel.State state,
            String entryId, int newCount) {
        QueueLockPolicy.Decision decision = QueueLockPolicy.check(state.queue(), entryId,
                QueueLockPolicy.Operation.SET_COUNT, newCount);
        if (!decision.allowed()) {
            return ProductionQueueModel.reject(state, decision.code(), decision.reason());
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry old = state.queue().entries().get(index);
        QueueEntry updated = new QueueEntry(old.entryId(), old.targetKey(), old.displayKey(),
                newCount, old.tags(), old.manualTree(), old.pins(), old.confirmedDone(),
                old.state(), old.orderIndex());
        return persisted(state, ProductionQueueModel.replaceAt(state.queue(), index, updated),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome removeEntry(ProductionQueueModel.State state,
            String entryId) {
        QueueLockPolicy.Decision decision = QueueLockPolicy.check(state.queue(), entryId,
                QueueLockPolicy.Operation.REMOVE, 0);
        if (!decision.allowed()) {
            return ProductionQueueModel.reject(state, decision.code(), decision.reason());
        }
        List<QueueEntry> entries = new ArrayList<>();
        for (QueueEntry entry : state.queue().entries()) {
            if (!entry.entryId().equals(entryId)) {
                entries.add(entry);
            }
        }
        if (entries.size() == state.queue().entries().size()) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        entries = reindex(entries);
        ProductionQueue q = state.queue();
        String selected = entryId.equals(q.selectedEntryId()) ? null : q.selectedEntryId();
        LinkedHashMap<String, String> bindings = new LinkedHashMap<>(state.orderBindings());
        bindings.remove(entryId);
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), selected, entries,
                q.running(), q.paused(), q.revision() + 1L);
        return ProductionQueueModel.changed(next, bindings, ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome startEntry(ProductionQueueModel.State state,
            String entryId) {
        QueueLockPolicy.Decision decision = QueueLockPolicy.check(state.queue(), entryId,
                QueueLockPolicy.Operation.START, 0);
        if (!decision.allowed()) {
            return ProductionQueueModel.reject(state, decision.code(), decision.reason());
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry old = state.queue().entries().get(index);
        QueueEntry planning = withState(old, QueueEntryState.PLANNING);
        List<QueueEntry> entries = ProductionQueueModel.replaceAt(state.queue(), index, planning);
        ProductionQueue q = state.queue();
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), entryId, entries, true,
                false, q.revision() + 1L);
        LinkedHashMap<String, String> bindings = new LinkedHashMap<>(state.orderBindings());
        bindings.remove(entryId);
        return ProductionQueueModel.changed(next, bindings,
                ProductionQueueModel.EVENT_PLAN_START_REQUESTED);
    }

    public static ProductionQueueModel.Outcome setRunning(ProductionQueueModel.State state,
            boolean running) {
        ProductionQueue q = state.queue();
        boolean nextRunning = running;
        boolean nextPaused = !running;
        if (q.running() == nextRunning && q.paused() == nextPaused) {
            return ProductionQueueModel.unchanged(state);
        }
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), q.selectedEntryId(),
                q.entries(), nextRunning, nextPaused, q.revision() + 1L);
        return ProductionQueueModel.changed(next, state.orderBindings(),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    /** Transient binding only: changed stays false so the adapter must not persist it. */
    public static ProductionQueueModel.Outcome bindOrder(ProductionQueueModel.State state,
            String entryId, String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "invalid_order_id");
        }
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        if (entry.state() != QueueEntryState.PLANNING
                && entry.state() != QueueEntryState.EXECUTING) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_binding_illegal");
        }
        String existing = state.orderBindings().get(entryId);
        if (existing != null) {
            if (existing.equals(orderId)) {
                return ProductionQueueModel.unchanged(state);
            }
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL,
                    "order_binding_conflict");
        }
        return new ProductionQueueModel.Outcome(true, false, state.withBinding(entryId, orderId),
                null, null, null);
    }

    public static ProductionQueueModel.Outcome markExecuting(ProductionQueueModel.State state,
            String entryId, String orderId) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        if (entry.state() == QueueEntryState.EXECUTING && matches(state, entryId, orderId)) {
            return ProductionQueueModel.unchanged(state);
        }
        if (entry.state() != QueueEntryState.PLANNING || !matches(state, entryId, orderId)) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_mismatch");
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry executing = withState(entry, QueueEntryState.EXECUTING);
        ProductionQueue next = new ProductionQueue(state.queue().queueId(), state.queue().scope(),
                state.queue().selectedEntryId(), ProductionQueueModel.replaceAt(state.queue(), index,
                        executing), state.queue().running(), state.queue().paused(),
                state.queue().revision() + 1L);
        return ProductionQueueModel.changed(next, state.orderBindings(),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome onConfirmedProgress(ProductionQueueModel.State state,
            String entryId, String orderId, int confirmedProduced) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        if (!ProductionQueueModel.isActive(entry.state())) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_not_active");
        }
        if (!matches(state, entryId, orderId)) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_mismatch");
        }
        if (confirmedProduced < 0) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "invalid_confirmed");
        }
        if (confirmedProduced <= entry.confirmedDone()) {
            return ProductionQueueModel.unchanged(state);
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry updated = new QueueEntry(entry.entryId(), entry.targetKey(), entry.displayKey(),
                entry.count(), entry.tags(), entry.manualTree(), entry.pins(), confirmedProduced,
                entry.state(), entry.orderIndex());
        return persisted(state, ProductionQueueModel.replaceAt(state.queue(), index, updated),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome onCompleted(ProductionQueueModel.State state,
            String entryId, String orderId, int confirmedProduced) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        if (entry.state() != QueueEntryState.EXECUTING || !matches(state, entryId, orderId)) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL,
                    entry.state() == QueueEntryState.EXECUTING ? "order_mismatch" : "order_not_executing");
        }
        if (confirmedProduced < 0) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "invalid_confirmed");
        }
        if (confirmedProduced < entry.count()) {
            return ProductionQueueModel.reject(state, OUTPUT_INCOMPLETE, "output_incomplete");
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry completed = new QueueEntry(entry.entryId(), entry.targetKey(), entry.displayKey(),
                entry.count(), entry.tags(), entry.manualTree(), entry.pins(), confirmedProduced,
                QueueEntryState.COMPLETED, entry.orderIndex());
        ProductionQueue q = state.queue();
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), null,
                ProductionQueueModel.replaceAt(q, index, completed), q.running(), q.paused(),
                q.revision() + 1L);
        return ProductionQueueModel.changed(next, state.orderBindings(),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome onOrderWaitingManual(
            ProductionQueueModel.State state, String entryId, String orderId, String reasonCode) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        if (entry.state() != QueueEntryState.PLANNING || !matches(state, entryId, orderId)) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_mismatch");
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry waiting = withState(entry, QueueEntryState.WAITING_MANUAL);
        ProductionQueue q = state.queue();
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), entryId,
                ProductionQueueModel.replaceAt(q, index, waiting), false, true,
                q.revision() + 1L);
        return ProductionQueueModel.changed(next, state.orderBindings(),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome onOrderFailed(ProductionQueueModel.State state,
            String entryId, String orderId, String reasonCode) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        if (!ProductionQueueModel.isActive(entry.state()) || !matches(state, entryId, orderId)) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_mismatch");
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry failed = withState(entry, QueueEntryState.FAILED);
        ProductionQueue q = state.queue();
        String selected = entryId.equals(q.selectedEntryId()) ? null : q.selectedEntryId();
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), selected,
                ProductionQueueModel.replaceAt(q, index, failed), false, true,
                q.revision() + 1L);
        return ProductionQueueModel.changed(next, state.orderBindings(),
                ProductionQueueModel.EVENT_QUEUE_CHANGED);
    }

    public static ProductionQueueModel.Outcome onOrderCancelled(ProductionQueueModel.State state,
            String entryId, String orderId, boolean partial) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), entryId);
        if (entry == null) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "entry_not_found");
        }
        if (ProductionQueueModel.isTerminal(entry.state())) {
            return ProductionQueueModel.unchanged(state);
        }
        boolean active = ProductionQueueModel.isActive(entry.state());
        if (active && !matches(state, entryId, orderId)) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "order_mismatch");
        }
        if (!active && entry.state() != QueueEntryState.QUEUED) {
            return ProductionQueueModel.reject(state, QueueLockPolicy.ILLEGAL, "cancel_state_illegal");
        }
        int index = ProductionQueueModel.indexOf(state.queue(), entryId);
        QueueEntry cancelled = withState(entry, QueueEntryState.CANCELLED);
        ProductionQueue q = state.queue();
        String selected = active ? null : q.selectedEntryId();
        boolean running = active ? false : q.running();
        boolean paused = active ? true : q.paused();
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), selected,
                ProductionQueueModel.replaceAt(q, index, cancelled), running, paused,
                q.revision() + 1L);
        ProductionQueueModel.Outcome outcome = ProductionQueueModel.changed(next,
                state.orderBindings(), ProductionQueueModel.EVENT_QUEUE_CHANGED);
        return partial ? new ProductionQueueModel.Outcome(outcome.accepted(), true, outcome.state(),
                outcome.code(), "cancel_partial", outcome.event()) : outcome;
    }

    public static List<QueueEntry> reindex(List<QueueEntry> entries) {
        List<QueueEntry> result = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            QueueEntry e = entries.get(i);
            result.add(new QueueEntry(e.entryId(), e.targetKey(), e.displayKey(), e.count(),
                    e.tags(), e.manualTree(), e.pins(), e.confirmedDone(), e.state(), i));
        }
        return List.copyOf(result);
    }

    private static QueueEntry withState(QueueEntry entry, QueueEntryState state) {
        return new QueueEntry(entry.entryId(), entry.targetKey(), entry.displayKey(), entry.count(),
                entry.tags(), entry.manualTree(), entry.pins(), entry.confirmedDone(), state,
                entry.orderIndex());
    }

    private static boolean matches(ProductionQueueModel.State state, String entryId, String orderId) {
        return orderId != null && orderId.equals(state.orderBindings().get(entryId));
    }

    private static ProductionQueueModel.Outcome persisted(ProductionQueueModel.State state,
            List<QueueEntry> entries, String event) {
        ProductionQueue q = state.queue();
        ProductionQueue next = new ProductionQueue(q.queueId(), q.scope(), q.selectedEntryId(),
                entries, q.running(), q.paused(), q.revision() + 1L);
        return ProductionQueueModel.changed(next, state.orderBindings(), event);
    }
}
