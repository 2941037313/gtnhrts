package com.gtnhrts.rts.test.core.module.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/** Deterministic recording sink for pure module tests. */
public final class RecordingSink implements DiagnosticSink {

    private final List<DiagnosticEvent> events = new ArrayList<>();

    @Override
    public void emit(DiagnosticEvent event) {
        events.add(java.util.Objects.requireNonNull(event, "event"));
    }

    public List<DiagnosticEvent> events() {
        return List.copyOf(events);
    }

    public List<DiagnosticEvent> withCode(String code) {
        List<DiagnosticEvent> matches = new ArrayList<>();
        for (DiagnosticEvent event : events) {
            if (code.equals(event.reasonCode())) {
                matches.add(event);
            }
        }
        return List.copyOf(matches);
    }

    public void clear() {
        events.clear();
    }
}
