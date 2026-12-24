package com.gtnhrts.rts.test.core.ledger.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/** Captures ledger diagnostics; optionally throws to verify isolation. */
public final class RecordingSink implements DiagnosticSink {

    public final List<DiagnosticEvent> events = new ArrayList<>();
    public boolean throwOnEmit;

    @Override
    public void emit(DiagnosticEvent event) {
        if (throwOnEmit) {
            throw new IllegalStateException("injected diagnostic failure");
        }
        events.add(event);
    }

    public long count(String reasonCode, String messageKey) {
        return events.stream()
                .filter(event -> reasonCode.equals(event.reasonCode()))
                .filter(event -> messageKey.equals(event.fields().get("messageKey")))
                .count();
    }
}
