package com.gtnhrts.rts.architect.projection;

import java.util.Objects;

/** Complete cache identity; any field difference is a different entry. */
public record ProjectionRenderKey(String planId, String planHash, long worldRevision, String modelHash,
        int configHash, int dimension) {
    public ProjectionRenderKey {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(planHash, "planHash");
        if (worldRevision < 0) throw new IllegalArgumentException("worldRevision must be >= 0");
        Objects.requireNonNull(modelHash, "modelHash");
    }
}
