package com.gtnhrts.rts.test.core.command.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/** Recording diagnostic sink that can optionally throw after recording to test isolation. */
public final class RecordingSink implements DiagnosticSink {

    private final List<DiagnosticEvent> events = new ArrayList<>();
    private boolean alwaysThrow;
    private boolean throwNext;

    @Override
    public void emit(DiagnosticEvent event) {
        events.add(event);
        if (alwaysThrow || throwNext) {
            throwNext = false;
            throw new IllegalStateException("injected diagnostic sink failure");
        }
    }

    public List<DiagnosticEvent> events() {
        return List.copyOf(events);
    }

    public DiagnosticEvent last() {
        if (events.isEmpty()) {
            throw new IllegalStateException("no diagnostic event recorded");
        }
        return events.get(events.size() - 1);
    }

    public void setAlwaysThrow(boolean value) {
        this.alwaysThrow = value;
    }

    public void throwNextEmit() {
        this.throwNext = true;
    }

    public void clear() {
        events.clear();
    }
}
