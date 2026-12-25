package com.gtnhrts.rts.addons.devtools;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.event.DomainEvent;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.event.EventSubscriber;
import com.gtnhrts.rts.core.event.SubscriptionId;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;

/** Bounded ring recorder; subscribes only between attach/detach, never stores raw payload values. */
public final class TraceRecorder implements DiagnosticSink {
    private final int capacity;
    private final Deque<ReplayEvent> ring = new ArrayDeque<>();
    private long nextSeq = 1L;
    private long lastTick;
    private long dropped;
    private DomainEventBus bus;
    private EventSubscriber subscriber;
    public TraceRecorder() { this(10_000); }
    public TraceRecorder(int capacity) { if (capacity <= 0 || capacity > 1_000_000) throw new IllegalArgumentException("invalid capacity"); this.capacity = capacity; }
    public synchronized boolean attach(DomainEventBus bus) {
        if (bus == null || this.bus != null) return false;
        EventSubscriber s = this::accept;
        SubscriptionId id = new SubscriptionId("devtools.recorder");
        try { bus.subscribe(id, new LinkedHashSet<>(Set.of("task", "instruction", "queue", "control", "module", "plan", "build", "storage", "async")), s); }
        catch (RuntimeException conflict) { return false; }
        this.bus = bus; this.subscriber = s; return true;
    }
    public synchronized boolean detach() {
        if (bus == null) return false;
        try { return bus.unsubscribe(new SubscriptionId("devtools.recorder")); } finally { bus = null; subscriber = null; }
    }
    public synchronized boolean attached() { return bus != null; }
    public synchronized int capacity() { return capacity; }
    public synchronized int size() { return ring.size(); }
    public synchronized long dropped() { return dropped; }
    private void accept(DomainEvent event) {
        if (event == null) return;
        record(ReplayTraceHelper.event(nextSeq, event.tick(), event.topic(), event.aggregateId(), event.aggregateId(), event.fields()));
    }
    public synchronized void record(ReplayEvent event) {
        if (event == null) return;
        if (ring.size() >= capacity) { ring.removeFirst(); dropped++; }
        long tick = Math.max(event.tick(), lastTick); lastTick = tick;
        ring.addLast(new ReplayEvent(nextSeq++, tick, event.kind(), event.source(), event.target(), event.payloadDigest(), event.redactedFields()));
    }
    /** P010 sink bridge; only owns data when explicitly installed/enabled, emits no subscriptions itself. */
    @Override public void emit(DiagnosticEvent event) {
        if (event == null) return;
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("reasonCode", event.reasonCode()); fields.put("moduleId", event.moduleId());
        fields.put("severity", String.valueOf(event.severity()));
        fields.put("messageKey", event.fields().getOrDefault("messageKey", ""));
        fields.put("operationId", event.operationId() == null ? "" : event.operationId());
        synchronized (this) {
            record(ReplayTraceHelper.event(nextSeq, event.atMs(), "diagnostic", event.moduleId() == null ? "unknown" : event.moduleId(),
                    event.operationId() == null ? "diagnostic" : event.operationId(), fields));
        }
    }
    public synchronized ReplayTrace snapshot(String traceId) {
        return new ReplayTrace(traceId, new ArrayList<>(ring));
    }
    public synchronized void clear() { ring.clear(); nextSeq = 1L; dropped = 0; lastTick = 0; }
    private static final class ReplayTraceHelper {
        static ReplayEvent event(long seq, long tick, String kind, String source, String target, Map<String,String> fields) {
            return TraceRedactor.event(seq, tick, kind, source, target, fields);
        }
    }
}
