package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/** Thread-safe recording diagnostic sink for tests. */
public final class RecordingSink implements DiagnosticSink {
    private final List<DiagnosticEvent> events = new ArrayList<>();
    @Override public synchronized void emit(DiagnosticEvent event) { events.add(java.util.Objects.requireNonNull(event, "event")); }
    public synchronized List<DiagnosticEvent> events() { return List.copyOf(events); }
    public synchronized List<String> codes() { return events.stream().map(DiagnosticEvent::reasonCode).toList(); }
    public synchronized long count(String code) { return events.stream().filter(e -> e.reasonCode().equals(code)).count(); }
    public synchronized void clear() { events.clear(); }
}
