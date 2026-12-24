package com.gtnhrts.rts.api.diag;

import java.util.Map;
import java.util.Objects;

public record DiagnosticEvent(
        long seq,
        long atMs,
        String moduleId,
        String reasonCode,
        Severity severity,
        String operationId,
        String sessionId,
        Map<String, String> fields,
        String exceptionClass,
        String stackRef) {

    public DiagnosticEvent {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(sessionId, "sessionId");
        fields = Map.copyOf(Objects.requireNonNull(fields, "fields"));
    }
}
