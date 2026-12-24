package com.gtnhrts.rts.api.storage;

import com.gtnhrts.rts.api.resource.MatchMode;
import java.util.Objects;

/** Transfer limits; exactDefault never allows equivalent-item substitution or partial moves. */
public record TransferPolicy(
        MatchMode match,
        boolean allowPartial,
        boolean wholeStackOnly,
        boolean wholeContainerOnly,
        int maxSteps,
        int timeoutTicks) {

    public TransferPolicy {
        Objects.requireNonNull(match, "match");
        if (maxSteps <= 0) {
            throw new IllegalArgumentException("maxSteps must be > 0");
        }
        if (timeoutTicks <= 0) {
            throw new IllegalArgumentException("timeoutTicks must be > 0");
        }
    }

    public static TransferPolicy exactDefault() {
        return new TransferPolicy(MatchMode.EXACT, false, false, false, 64, 200);
    }
}
