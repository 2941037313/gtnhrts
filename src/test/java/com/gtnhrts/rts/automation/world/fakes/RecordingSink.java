package com.gtnhrts.rts.automation.world.fakes;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/** Recording diagnostic sink used to assert the RTS-INT-007 whitelist and counts. */
public final class RecordingSink implements DiagnosticSink {

    private final List<DiagnosticEvent> events = new ArrayList<>();

    @Override
    public void emit(DiagnosticEvent event) {
        events.add(event);
    }

    public List<DiagnosticEvent> events() {
        return List.copyOf(events);
    }

    public DiagnosticEvent last() {
        if (events.isEmpty()) {
            throw new IllegalStateException("no diagnostic events recorded");
        }
        return events.get(events.size() - 1);
    }

    public void clear() {
        events.clear();
    }
}
