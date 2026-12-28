package com.gtnhrts.rts.automation.production.queue;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import com.gtnhrts.rts.api.plan.QueueService;
import com.gtnhrts.rts.autocore.production.queue.ProductionQueueModel;
import com.gtnhrts.rts.autocore.production.queue.QueueAutoAdvance;
import com.gtnhrts.rts.autocore.production.queue.QueueEntryStateMachine;
import com.gtnhrts.rts.autocore.production.queue.QueueLockPolicy;
import com.gtnhrts.rts.autocore.production.queue.QueueMergePolicy;
import com.gtnhrts.rts.autocore.production.queue.QueueRecoverySanitizer;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** C05 QueueService adapter: pure transition -> P009 save -> commit -> event, all per scope. */
public final class QueueServiceAdapter implements QueueService {

    private final QueueStore store;
    private final QueueScopeRegistry registry;
    private final QueueEventPublisher publisher;

    public QueueServiceAdapter(QueueStore store, QueueScopeRegistry registry,
            QueueEventPublisher publisher) {
        this.store = Objects.requireNonNull(store, "store");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
    }

    @Override
    public ProductionQueue snapshot(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            return slot.state.queue();
        });
    }

    @Override
    public QueueEntry enqueue(ScopeId scope, String targetKey, int count, boolean manualTree,
            Map<String, String> pins, boolean pinned, CancelToken cancel) {
        Objects.requireNonNull(scope, "scope");
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, null)) {
                return null;
            }
            String entryId = nextEntryId(slot);
            QueueMergePolicy.EnqueuePlan plan = QueueMergePolicy.enqueue(slot.state, entryId,
                    targetKey, targetKey, count, List.of(), manualTree, pins, pinned);
            if (!plan.accepted()) {
                reject(slot, plan.code(), plan.reason(), entryId);
                return null;
            }
            ProductionQueueModel.Outcome changed = new ProductionQueueModel.Outcome(true, true,
                    plan.state(), null, null, ProductionQueueModel.EVENT_QUEUE_CHANGED);
            if (!commit(slot, changed, plan.entry().entryId())) {
                return null;
            }
            if (cancel == null || !cancel.isCancelled()) {
                advance(slot);
            }
            QueueEntry current = ProductionQueueModel.entry(slot.state.queue(),
                    plan.entry().entryId());
            return current == null ? plan.entry() : current;
        });
    }

    @Override
    public boolean setCount(ScopeId scope, String entryId, int count) {
        Objects.requireNonNull(scope, "scope");
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.setCount(slot.state,
                    entryId, count);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            return commit(slot, outcome, entryId);
        });
    }

    @Override
    public boolean removeEntry(ScopeId scope, String entryId) {
        Objects.requireNonNull(scope, "scope");
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.removeEntry(slot.state,
                    entryId);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            return commit(slot, outcome, entryId);
        });
    }

    @Override
    public void setRunning(ScopeId scope, boolean running) {
        Objects.requireNonNull(scope, "scope");
        registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, null)) {
                return null;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.setRunning(slot.state,
                    running);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), null);
                return null;
            }
            if (!commit(slot, outcome, null)) {
                return null;
            }
            if (running) {
                advance(slot);
            }
            return null;
        });
    }

    @Override
    public void startEntry(ScopeId scope, String entryId) {
        Objects.requireNonNull(scope, "scope");
        registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return null;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.startEntry(slot.state,
                    entryId);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return null;
            }
            commit(slot, outcome, entryId);
            return null;
        });
    }

    boolean bindOrder(ScopeId scope, String entryId, String orderId) {
        Objects.requireNonNull(scope, "scope");
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.bindOrder(slot.state,
                    entryId, orderId);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            // Binding is deliberately transient: no save, revision increment or event.
            slot.state = outcome.state();
            return true;
        });
    }

    boolean markExecuting(ScopeId scope, String entryId, String orderId) {
        return callback(scope, entryId, outcome -> QueueEntryStateMachine.markExecuting(
                outcome, entryId, orderId));
    }

    boolean onConfirmedProgress(ScopeId scope, String entryId, String orderId, int produced) {
        return callback(scope, entryId, state -> QueueEntryStateMachine.onConfirmedProgress(state,
                entryId, orderId, produced));
    }

    boolean onCompleted(ScopeId scope, String entryId, String orderId, int produced) {
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.onCompleted(slot.state,
                    entryId, orderId, produced);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            boolean success = commit(slot, outcome, entryId);
            if (success && outcome.changed()) {
                advance(slot);
            }
            return success;
        });
    }

    boolean onWaitingManual(ScopeId scope, String entryId, String orderId, String reasonCode) {
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.onOrderWaitingManual(
                    slot.state, entryId, orderId, reasonCode);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            boolean success = commit(slot, outcome, entryId);
            if (success && outcome.changed() && reasonCode != null && !reasonCode.isBlank()) {
                publisher.diagnostic(reasonCode, "planning_waiting_manual", scope, entryId,
                        Map.of("orderId", orderId == null ? "" : orderId));
            }
            return success;
        });
    }

    boolean onOrderFailed(ScopeId scope, String entryId, String orderId, String reasonCode) {
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.onOrderFailed(slot.state,
                    entryId, orderId, reasonCode);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            boolean success = commit(slot, outcome, entryId);
            if (success && outcome.changed() && reasonCode != null && !reasonCode.isBlank()) {
                publisher.diagnostic(reasonCode, "order_failed", scope, entryId,
                        Map.of("orderId", orderId == null ? "" : orderId));
            }
            return success;
        });
    }

    boolean onOrderCancelled(ScopeId scope, String entryId, String orderId, boolean partial) {
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = QueueEntryStateMachine.onOrderCancelled(
                    slot.state, entryId, orderId, partial);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            boolean success = commit(slot, outcome, entryId);
            if (success && outcome.changed() && (partial || "cancel_partial".equals(outcome.reason()))) {
                publisher.diagnostic(QueueEntryStateMachine.CANCEL_PARTIAL, "cancel_partial", scope,
                        entryId, Map.of("orderId", orderId == null ? "" : orderId));
            }
            return success;
        });
    }

    boolean checkUnsupported(ScopeId scope) {
        return QueueStore.supports(scope);
    }

    private boolean callback(ScopeId scope, String entryId,
            java.util.function.Function<ProductionQueueModel.State, ProductionQueueModel.Outcome> call) {
        Objects.requireNonNull(scope, "scope");
        return registry.withScope(scope, () -> {
            QueueScopeRegistry.Slot slot = registry.slot(scope);
            ensureLoaded(slot);
            if (!writable(slot, entryId)) {
                return false;
            }
            ProductionQueueModel.Outcome outcome = call.apply(slot.state);
            if (!outcome.accepted()) {
                reject(slot, outcome.code(), outcome.reason(), entryId);
                return false;
            }
            if (!outcome.changed()) {
                return true;
            }
            return commit(slot, outcome, entryId);
        });
    }

    private void ensureLoaded(QueueScopeRegistry.Slot slot) {
        if (slot.loaded) {
            return;
        }
        slot.loaded = true;
        QueueStore.LoadOutcome load = store.load(slot.scope);
        if (load.unsupported()) {
            slot.unsupported = true;
            slot.state = ProductionQueueModel.empty(slot.scope, generatedQueueId(slot.scope));
            return;
        }
        if (load.corrupt() || load.unavailable()) {
            slot.corrupt = load.corrupt();
            slot.unavailable = load.unavailable();
            slot.state = ProductionQueueModel.empty(slot.scope, generatedQueueId(slot.scope));
            publisher.diagnostic(QueueEntryStateMachine.RECOVERY, load.reason(), slot.scope, null,
                    load.dataCode() == null ? Map.of() : Map.of("dataCode", load.dataCode()));
            return;
        }
        if (load.record() == null) {
            slot.state = ProductionQueueModel.empty(slot.scope, generatedQueueId(slot.scope));
            return;
        }
        QueueRecoverySanitizer.Recovered recovered = QueueRecoverySanitizer.sanitize(
                load.record().stored(), generatedQueueId(slot.scope));
        slot.state = new ProductionQueueModel.State(recovered.queue(), Map.of());
        slot.checksum = load.record().checksum();
        if (!recovered.issues().isEmpty()) {
            publisher.diagnostic(QueueEntryStateMachine.RECOVERY, "queue_recovered_with_issues",
                    slot.scope, null,
                    Map.of("issues", String.join(",", recovered.issues()),
                            "count", Integer.toString(recovered.issues().size())));
        }
    }

    private boolean writable(QueueScopeRegistry.Slot slot, String entryId) {
        if (slot.unsupported) {
            reject(slot, QueueLockPolicy.ILLEGAL, "unsupported_scope", entryId);
            return false;
        }
        if (slot.unavailable) {
            reject(slot, QueueEntryStateMachine.RECOVERY, "store_unavailable", entryId);
            return false;
        }
        return true;
    }

    private boolean commit(QueueScopeRegistry.Slot slot, ProductionQueueModel.Outcome outcome,
            String entryId) {
        if (!outcome.accepted()) {
            reject(slot, outcome.code(), outcome.reason(), entryId);
            return false;
        }
        if (!outcome.changed()) {
            return true;
        }
        String expected = slot.corrupt ? null : slot.checksum;
        if (slot.corrupt) {
            try {
                store.recoverCorrupt(slot.scope);
            } catch (QueueStore.QueueStoreException failure) {
                publisher.diagnostic(QueueEntryStateMachine.RECOVERY, failure.reason(), slot.scope,
                        entryId, failure.dataCode() == null ? Map.of()
                                : Map.of("dataCode", failure.dataCode()));
                return false;
            }
        }
        String newChecksum;
        try {
            newChecksum = store.save(slot.scope, outcome.state().queue(), expected);
        } catch (QueueStore.QueueStoreException failure) {
            publisher.diagnostic(QueueEntryStateMachine.RECOVERY, failure.reason(), slot.scope,
                    entryId, failure.dataCode() == null ? Map.of()
                            : Map.of("dataCode", failure.dataCode()));
            return false;
        }
        slot.state = outcome.state();
        slot.checksum = newChecksum;
        slot.corrupt = false;
        if (outcome.event() != null) {
            String eventEntry = ProductionQueueModel.EVENT_PLAN_START_REQUESTED.equals(outcome.event())
                    ? slot.state.queue().selectedEntryId() : entryId;
            try {
                publisher.publish(new QueueEventPublisher.Event(outcome.event(), slot.scope,
                        slot.state.queue(), eventEntry));
            } catch (RuntimeException listenerFailure) {
                publisher.diagnostic(QueueEntryStateMachine.RECOVERY, "event_listener_failed",
                        slot.scope, entryId, Map.of());
            }
        }
        return true;
    }

    private boolean advance(QueueScopeRegistry.Slot slot) {
        ProductionQueueModel.Outcome outcome = QueueAutoAdvance.advanceIfIdle(slot.state);
        if (!outcome.accepted()) {
            reject(slot, outcome.code(), outcome.reason(), null);
            return false;
        }
        if (!outcome.changed()) {
            return true;
        }
        return commit(slot, outcome, slot.state.queue().selectedEntryId());
    }

    private void reject(QueueScopeRegistry.Slot slot, String code, String reason, String entryId) {
        publisher.diagnostic(code, reason, slot.scope, entryId, Map.of());
    }

    private String nextEntryId(QueueScopeRegistry.Slot slot) {
        String id;
        do {
            slot.nextEntrySequence++;
            id = "entry-" + slot.nextEntrySequence;
        } while (ProductionQueueModel.entry(slot.state.queue(), id) != null);
        return id;
    }

    private static String generatedQueueId(ScopeId scope) {
        return "queue-" + Integer.toHexString(scope.toString().hashCode());
    }
}
