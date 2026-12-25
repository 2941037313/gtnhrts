package com.gtnhrts.rts.api.plan;

import java.util.Objects;
import java.util.Optional;

/**
 * C05 dynamic dispatch decision; absent station means wait rather than an invented fallback.
 * C05 erratum: the frozen draft called this component {@code wait}, which javac rejects as a
 * record component name (it conflicts with Object.wait); the accessor/position is waitRequired.
 */
public record DispatchDecision(Optional<String> stationId, boolean waitRequired, String reasonCode) {
    public DispatchDecision {
        Objects.requireNonNull(stationId, "stationId");
        Objects.requireNonNull(reasonCode, "reasonCode");
    }
}
