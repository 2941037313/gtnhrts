package com.gtnhrts.rts.automation.production.queue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.autocore.production.queue.ProductionQueueModel;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** One serialized queue state cell per scope; never persisted. */
public final class QueueScopeRegistry {

    private final ConcurrentHashMap<ScopeId, Slot> slots = new ConcurrentHashMap<>();

    public Slot slot(ScopeId scope) {
        Objects.requireNonNull(scope, "scope");
        return slots.computeIfAbsent(scope, Slot::new);
    }

    public <T> T withScope(ScopeId scope, Supplier<T> action) {
        Objects.requireNonNull(action, "action");
        Slot slot = slot(scope);
        synchronized (slot.monitor) {
            return action.get();
        }
    }

    public static final class Slot {
        final Object monitor = new Object();
        final ScopeId scope;
        boolean loaded;
        boolean unsupported;
        boolean unavailable;
        boolean corrupt;
        int nextEntrySequence;
        ProductionQueueModel.State state;
        String checksum;

        Slot(ScopeId scope) {
            this.scope = scope;
        }

        public ScopeId scope() {
            return scope;
        }
    }
}
