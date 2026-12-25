package com.gtnhrts.rts.addons.devtools;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.event.DomainEventBus;
import java.util.Optional;

/** Default-off lifecycle owner. Disabled instance has no recorder, subscription and no threads. */
public final class DevtoolsModule {
    private final DomainEventBus bus;
    private final int capacity;
    private TraceRecorder recorder;
    public DevtoolsModule(DomainEventBus bus) { this(bus, 10_000); }
    public DevtoolsModule(DomainEventBus bus, int capacity) { this.bus = bus; this.capacity = capacity; }
    public synchronized boolean enabled() { return recorder != null; }
    public synchronized boolean enable() {
        if (recorder != null) return false;
        TraceRecorder candidate = new TraceRecorder(capacity);
        if (bus != null && !candidate.attach(bus)) return false;
        recorder = candidate; return true;
    }
    public synchronized boolean disable() {
        if (recorder == null) return false;
        TraceRecorder old = recorder; recorder = null; old.detach(); return true;
    }
    public synchronized Optional<TraceRecorder> recorder() { return Optional.ofNullable(recorder); }
    public synchronized boolean emitDiagnostic(DiagnosticEvent event) {
        DiagnosticSink sink = recorder; if (sink == null) return false; sink.emit(event); return true;
    }
    public synchronized Optional<DevtoolsView> view() { return Optional.ofNullable(recorder).map(r -> new DevtoolsView(true, r.attached(), r.size(), r.dropped(), r.capacity())); }
}
