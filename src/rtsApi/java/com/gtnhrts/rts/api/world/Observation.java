package com.gtnhrts.rts.api.world;

import java.util.Objects;

public record Observation(long observedAtTick, long worldRevision, String source, Confidence confidence) {

    public Observation {
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        if (worldRevision < 0) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(confidence, "confidence");
    }
}
