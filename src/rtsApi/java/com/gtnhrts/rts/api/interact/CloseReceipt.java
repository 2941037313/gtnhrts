package com.gtnhrts.rts.api.interact;

import com.gtnhrts.rts.api.world.Observation;
import java.util.Objects;

public record CloseReceipt(
        String sessionId,
        CloseStatus status,
        CursorView cursor,
        Observation observed,
        String diagnosticCode) {

    public CloseReceipt {
        Objects.requireNonNull(sessionId, "sessionId");
        if (sessionId.isEmpty()) {
            throw new IllegalArgumentException("sessionId must not be empty");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(cursor, "cursor");
        Objects.requireNonNull(observed, "observed");
    }
}
