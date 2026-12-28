package com.gtnhrts.rts.automation.production.queue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.autocore.production.queue.ProductionQueueModel;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Post-commit queue event fan-out and bounded C05 diagnostic forwarding. */
public final class QueueEventPublisher {

    public static final String QUEUE_CHANGED = ProductionQueueModel.EVENT_QUEUE_CHANGED;
    public static final String PLAN_START_REQUESTED = ProductionQueueModel.EVENT_PLAN_START_REQUESTED;
    public static final String MODULE_ID = "production.queue";

    public record Event(String type, ScopeId scope, ProductionQueue queue, String entryId) {
        public Event {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(queue, "queue");
        }
    }

    @FunctionalInterface
    public interface Listener {
        void onQueueEvent(Event event);
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final DiagnosticSink sink;
    private final Clock clock;
    private final String sessionId;
    private final AtomicLong sequence = new AtomicLong();

    public QueueEventPublisher() {
        this(null, null, "queue");
    }

    public QueueEventPublisher(DiagnosticSink sink, Clock clock, String sessionId) {
        this.sink = sink;
        this.clock = sink == null ? null : Objects.requireNonNull(clock, "clock");
        this.sessionId = sessionId == null || sessionId.isBlank() ? "queue" : sessionId;
    }

    public void addListener(Listener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void publish(Event event) {
        Objects.requireNonNull(event, "event");
        for (Listener listener : listeners) {
            listener.onQueueEvent(event);
        }
    }

    public void diagnostic(String reasonCode, String reason, ScopeId scope, String entryId,
            Map<String, String> fields) {
        if (sink == null || reasonCode == null || reasonCode.isBlank()) {
            return;
        }
        java.util.LinkedHashMap<String, String> values = new java.util.LinkedHashMap<>();
        if (scope != null) {
            values.put("scope", scope.toString());
        }
        if (entryId != null && !entryId.isBlank()) {
            values.put("entryId", entryId);
        }
        if (reason != null && !reason.isBlank()) {
            values.put("reason", reason);
        }
        if (fields != null) {
            for (Map.Entry<String, String> field : fields.entrySet()) {
                if (field.getKey() != null && field.getValue() != null) {
                    values.put(field.getKey(), field.getValue());
                }
            }
        }
        try {
            sink.emit(new DiagnosticEvent(sequence.incrementAndGet(), clock.millis(), MODULE_ID,
                    reasonCode, Severity.WARN, "queue", sessionId, Map.copyOf(values), null, null));
        } catch (RuntimeException unavailable) {
            // Diagnostics never roll back an already persisted queue transition.
        }
    }
}
