package com.gtnhrts.rts.test.store.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

public final class RecordingSink implements DiagnosticSink {
    private final List<DiagnosticEvent> events = new ArrayList<>();

    @Override
    public void emit(DiagnosticEvent event) {
        events.add(event);
    }

    public List<DiagnosticEvent> events() {
        return List.copyOf(events);
    }

    public long count(String code) {
        return events.stream().filter(e -> code.equals(e.reasonCode())).count();
    }

    public void clear() {
        events.clear();
    }
}
