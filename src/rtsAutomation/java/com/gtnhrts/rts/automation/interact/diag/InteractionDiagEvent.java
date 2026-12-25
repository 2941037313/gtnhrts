package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.diag.Severity;
import java.util.*;

/** Event draft without seq/atMs; P010 owns sequencing/redaction/export. */
public record InteractionDiagEvent(String sessionId, String operationId, String reasonCode, Severity severity,
        Map<String, String> fields, long observedAtTick) {
    public InteractionDiagEvent {
        Objects.requireNonNull(sessionId, "sessionId"); if (sessionId.isBlank()) throw new IllegalArgumentException("sessionId required");
        operationId = operationId == null ? "" : operationId;
        if (!InteractionDiagCodes.isKnown(reasonCode)) throw new IllegalArgumentException("unknown interaction diagnostic code");
        Objects.requireNonNull(severity, "severity");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : Objects.requireNonNull(fields, "fields").entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null)
                throw new IllegalArgumentException("invalid event field");
            copy.put(e.getKey(), e.getValue());
        }
        fields = Collections.unmodifiableMap(copy);
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
}
