package com.gtnhrts.rts.test.core.task.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/** Captures P018 diagnostic events; optionally throws to verify isolation. */
public final class RecordingSink implements DiagnosticSink {

    private final List<DiagnosticEvent> events = new ArrayList<>();
    public boolean throwOnEmit;

    @Override
    public void emit(DiagnosticEvent event) {
        if (throwOnEmit) {
            throw new IllegalStateException("injected sink failure");
        }
        events.add(java.util.Objects.requireNonNull(event, "event"));
    }

    public List<DiagnosticEvent> events() {
        return List.copyOf(events);
    }

    public long count(String code) {
        return events.stream().filter(event -> code.equals(event.reasonCode())).count();
    }
}
