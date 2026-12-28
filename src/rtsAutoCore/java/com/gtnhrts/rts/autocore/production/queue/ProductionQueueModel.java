package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Pure immutable queue model plus transient active-order bindings (never persisted). */
public final class ProductionQueueModel {

    public static final String EVENT_QUEUE_CHANGED = "QUEUE_CHANGED";
    public static final String EVENT_PLAN_START_REQUESTED = "PLAN_START_REQUESTED";

    private ProductionQueueModel() {
    }

    public record State(ProductionQueue queue, Map<String, String> orderBindings) {
        public State {
            Objects.requireNonNull(queue, "queue");
            Objects.requireNonNull(orderBindings, "orderBindings");
            Map<String, QueueEntry> byId = new LinkedHashMap<>();
            for (QueueEntry entry : queue.entries()) {
                byId.put(entry.entryId(), entry);
            }
            TreeMap<String, String> retained = new TreeMap<>();
            for (Map.Entry<String, String> binding : orderBindings.entrySet()) {
                String entryId = Objects.requireNonNull(binding.getKey(), "binding entryId");
                String orderId = Objects.requireNonNull(binding.getValue(), "binding orderId");
                QueueEntry entry = byId.get(entryId);
                if (entry != null && (entry.state() == QueueEntryState.PLANNING
                        || entry.state() == QueueEntryState.EXECUTING) && !orderId.isBlank()) {
                    retained.put(entryId, orderId);
                }
            }
            orderBindings = Collections.unmodifiableMap(retained);
        }

        public Optional<String> orderIdFor(String entryId) {
            return Optional.ofNullable(orderBindings.get(entryId));
        }

        public State withBinding(String entryId, String orderId) {
            LinkedHashMap<String, String> next = new LinkedHashMap<>(orderBindings);
            next.put(entryId, orderId);
            return new State(queue, next);
        }
    }

    public record Outcome(boolean accepted, boolean changed, State state, String code, String reason,
            String event) {
        public Outcome {
            Objects.requireNonNull(state, "state");
            if (!accepted && code == null) {
                throw new IllegalArgumentException("rejected outcome requires code");
            }
        }

        public boolean persistentChange() {
            return accepted && changed;
        }
    }

    public static State empty(ScopeId scope, String queueId) {
        Objects.requireNonNull(scope, "scope");
        requireText(queueId, "queueId");
        return new State(new ProductionQueue(queueId, scope, null, List.of(), false, true, 0L), Map.of());
    }

    public static State state(ProductionQueue queue) {
        return new State(queue, Map.of());
    }

    public static Outcome reject(State state, String code, String reason) {
        return new Outcome(false, false, state, code, reason, null);
    }

    public static Outcome unchanged(State state) {
        return new Outcome(true, false, state, null, null, null);
    }

    public static Outcome changed(ProductionQueue queue, Map<String, String> bindings, String event) {
        return new Outcome(true, true, new State(queue, bindings), null, null, event);
    }

    public static QueueEntry entry(ProductionQueue queue, String entryId) {
        for (QueueEntry entry : queue.entries()) {
            if (entry.entryId().equals(entryId)) {
                return entry;
            }
        }
        return null;
    }

    public static List<QueueEntry> replaceAt(ProductionQueue queue, int index, QueueEntry value) {
        java.util.ArrayList<QueueEntry> entries = new java.util.ArrayList<>(queue.entries());
        entries.set(index, value);
        return List.copyOf(entries);
    }

    public static int indexOf(ProductionQueue queue, String entryId) {
        for (int i = 0; i < queue.entries().size(); i++) {
            if (queue.entries().get(i).entryId().equals(entryId)) {
                return i;
            }
        }
        return -1;
    }

    public static boolean isActive(QueueEntryState state) {
        return state == QueueEntryState.PLANNING || state == QueueEntryState.EXECUTING;
    }

    public static boolean isTerminal(QueueEntryState state) {
        return state == QueueEntryState.COMPLETED || state == QueueEntryState.FAILED
                || state == QueueEntryState.CANCELLED;
    }

    public static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
