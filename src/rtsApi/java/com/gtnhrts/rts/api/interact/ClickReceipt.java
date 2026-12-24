package com.gtnhrts.rts.api.interact;

import com.gtnhrts.rts.api.world.Observation;
import java.util.Objects;

/** One receipt per opId; UNKNOWN is never success and no status authorizes automatic replay. */
public record ClickReceipt(
        String opId,
        ClickStatus status,
        int acceptedCount,
        WindowIdentity window,
        Observation observed,
        String diagnosticCode) {

    public ClickReceipt {
        Objects.requireNonNull(opId, "opId");
        if (opId.isEmpty()) {
            throw new IllegalArgumentException("opId must not be empty");
        }
        Objects.requireNonNull(status, "status");
        if (acceptedCount < 0) {
            throw new IllegalArgumentException("acceptedCount must be >= 0");
        }
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(observed, "observed");
    }
}
