package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Diagnostic adapter for the ledger; diagnostic failures never alter ledger state. */
public final class LedgerAudit {

    private final DiagnosticSink sink;
    private final Clock clock;

    public LedgerAudit(DiagnosticSink sink, Clock clock) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void emit(String code, String messageKey, Severity severity, Map<String, String> details) {
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("messageKey", messageKey);
            if (details != null) {
                fields.putAll(details);
            }
            sink.emit(new DiagnosticEvent(0L, clock.millis(), "ledger", code, severity,
                    null, "ledger", fields, null, null));
        } catch (Throwable ignored) {
            // Diagnostics are observational and must not break conservation or recovery.
        }
    }
}
