package com.gtnhrts.rts.architect.blueprint.library;

import com.gtnhrts.rts.api.diag.*;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Sanitized P010 events: only opaque asset id, operation, revision, code and counters. */
public final class BlueprintLibraryDiagnostics {
    private final DiagnosticSink sink;
    private final Clock clock;
    private final String moduleId;
    private final String sessionId;
    private final AtomicLong seq = new AtomicLong();
    public BlueprintLibraryDiagnostics(DiagnosticSink sink, Clock clock, String moduleId, String sessionId) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.moduleId = moduleId == null || moduleId.isBlank() ? "architect-blueprint-library" : moduleId;
        this.sessionId = sessionId == null || sessionId.isBlank() ? "blueprint-library" : sessionId;
    }
    public void emit(String operation, String assetId, long revision, String code, String messageKey,
            Map<String, String> safeFields, Severity severity) {
        java.util.LinkedHashMap<String, String> fields = new java.util.LinkedHashMap<>();
        if (assetId != null && !assetId.isBlank()) fields.put("assetId", assetId);
        fields.put("operation", operation == null ? "" : operation);
        fields.put("libraryRevision", Long.toString(revision));
        fields.put("code", code == null ? "" : code);
        if (messageKey != null && !messageKey.isBlank()) fields.put("messageKey", messageKey);
        if (safeFields != null) for (Map.Entry<String, String> e : safeFields.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue().length() <= 64) fields.put(e.getKey(), e.getValue());
        }
        sink.emit(new DiagnosticEvent(seq.incrementAndGet(), clock.millis(), moduleId,
                code == null ? "" : code, severity == null ? Severity.INFO : severity,
                "", sessionId, fields, "", ""));
    }
}
